import WhispCore

/// Bridges the core's listener callbacks (delivered on Rust threads) into
/// `AsyncStream`s that `@MainActor` models can iterate. Only the latest
/// snapshot matters, so each stream keeps just the newest value.
extension WhispCoreProtocol {
  func sessionUpdates() -> AsyncStream<SessionState> {
    stream { subscribeSession(listener: Forwarder($0)) }
  }

  func outboxUpdates() -> AsyncStream<[OutboxItem]> {
    stream { subscribeOutbox(listener: Forwarder($0)) }
  }

  func inboxUpdates() -> AsyncStream<[InboxItem]> {
    stream { subscribeInbox(listener: Forwarder($0)) }
  }

  func friendsUpdates() -> AsyncStream<[Friend]> {
    stream { subscribeFriends(listener: Forwarder($0)) }
  }

  func friendRequestUpdates() -> AsyncStream<[FriendRequest]> {
    stream { subscribeFriendRequests(listener: Forwarder($0)) }
  }

  func groupsUpdates() -> AsyncStream<[GroupSummary]> {
    stream { subscribeGroups(listener: Forwarder($0)) }
  }

  func inboxCountUpdates() -> AsyncStream<InboxCounts> {
    stream { subscribeInboxCounts(listener: Forwarder($0)) }
  }

  func replaysUpdates() -> AsyncStream<[ReplayableFriend]> {
    stream { subscribeReplays(listener: Forwarder($0)) }
  }

  /// Throws `InvalidInput` for an empty group ID.
  func groupInboxUpdates(groupId: String) throws -> AsyncStream<[InboxItem]> {
    let (stream, continuation) = AsyncStream.makeStream(of: [InboxItem].self, bufferingPolicy: .bufferingNewest(1))
    do {
      let subscription = try subscribeGroupInbox(groupId: groupId, listener: Forwarder(continuation))
      continuation.onTermination = { _ in subscription.cancel() }
    } catch {
      continuation.finish()
      throw error
    }
    return stream
  }

  private func stream<Value: Sendable>(
    _ subscribe: (AsyncStream<Value>.Continuation) -> Subscription
  ) -> AsyncStream<Value> {
    AsyncStream(bufferingPolicy: .bufferingNewest(1)) { continuation in
      let subscription = subscribe(continuation)
      continuation.onTermination = { _ in subscription.cancel() }
    }
  }
}

private final class Forwarder<Value: Sendable>: Sendable {
  let continuation: AsyncStream<Value>.Continuation
  init(_ continuation: AsyncStream<Value>.Continuation) { self.continuation = continuation }
}

extension Forwarder: SessionListener where Value == SessionState {
  func onSessionChanged(state: SessionState) { continuation.yield(state) }
}

extension Forwarder: OutboxListener where Value == [OutboxItem] {
  func onOutboxChanged(items: [OutboxItem]) { continuation.yield(items) }
}

extension Forwarder: InboxListener where Value == [InboxItem] {
  func onInboxChanged(items: [InboxItem]) { continuation.yield(items) }
}

extension Forwarder: FriendsListener where Value == [Friend] {
  func onFriendsChanged(friends: [Friend]) { continuation.yield(friends) }
}

extension Forwarder: FriendRequestsListener where Value == [FriendRequest] {
  func onFriendRequestsChanged(requests: [FriendRequest]) { continuation.yield(requests) }
}

extension Forwarder: GroupsListener where Value == [GroupSummary] {
  func onGroupsChanged(groups: [GroupSummary]) { continuation.yield(groups) }
}

extension Forwarder: GroupInboxListener where Value == [InboxItem] {
  func onGroupInboxChanged(items: [InboxItem]) { continuation.yield(items) }
}

extension Forwarder: InboxCountsListener where Value == InboxCounts {
  func onInboxCountsChanged(counts: InboxCounts) { continuation.yield(counts) }
}

extension Forwarder: ReplaysListener where Value == [ReplayableFriend] {
  func onReplaysChanged(items: [ReplayableFriend]) { continuation.yield(items) }
}
