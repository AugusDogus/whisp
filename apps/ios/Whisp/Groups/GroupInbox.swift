import Observation
import WhispCore

/// A group's unread whisps, kept current by the core's group inbox listener
/// (core-contract.md, "Groups"): loads, inbox refreshes, acknowledgments,
/// blocks, and leaving all publish to it, so the screen never reloads by hand.
@Observable @MainActor
final class GroupInbox {
  let groupId: String
  private(set) var items: Loadable<[InboxItem]> = .loading

  init(groupId: String) {
    self.groupId = groupId
  }

  /// Applies every snapshot the core publishes until the calling task is
  /// cancelled, which cancels the subscription.
  func follow(core: any WhispCoreProtocol) async {
    let updates: AsyncStream<[InboxItem]>
    do {
      updates = try core.groupInboxUpdates(groupId: groupId)
    } catch {
      items = .failed(Problem(error))
      return
    }
    for await snapshot in updates { items = .loaded(snapshot) }
  }

  /// Loads the group's whisps, which also names their senders for later
  /// snapshots. The listener applies the result; it is applied here only
  /// while nothing is shown yet. Returns the loaded whisps, nil on failure.
  @discardableResult
  func load(core: any WhispCoreProtocol) async -> [InboxItem]? {
    do {
      let loaded = try await core.groupInbox(groupId: groupId)
      if items.value == nil { items = .loaded(loaded) }
      return loaded
    } catch {
      if items.value == nil { items = .failed(Problem(error)) }
      return nil
    }
  }
}

/// One sender's waiting whisps in a group, oldest first: a group's inbox
/// reads as people, not a log of every whisp.
struct GroupInboxSender: Identifiable, Equatable {
  /// The sender's user ID.
  let id: String
  /// Never empty, oldest first.
  let items: [InboxItem]

  var newest: InboxItem { items[items.count - 1] }

  /// One entry per sender, the most recent sender first.
  static func grouped(_ items: [InboxItem]) -> [GroupInboxSender] {
    Dictionary(grouping: items, by: \.senderId)
      .map { GroupInboxSender(id: $0.key, items: $0.value.sorted { $0.receivedAt < $1.receivedAt }) }
      .sorted { $0.newest.receivedAt > $1.newest.receivedAt }
  }
}
