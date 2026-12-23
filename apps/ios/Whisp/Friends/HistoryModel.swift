import Foundation
import Observation
import WhispCore

/// Only the active screen owns the expanded timeline. The core keeps a bounded
/// first page in memory for the next swipe.
@MainActor @Observable
final class HistoryModel {
  private var pages: [HistoryFilter: FriendHistoryPage] = [:]
  private(set) var filter: HistoryFilter
  private(set) var request = 0
  private(set) var loading = true
  private(set) var problem: Problem?
  private var older = false

  init(filter: HistoryFilter = .all) {
    self.filter = filter
  }

  var page: FriendHistoryPage? { pages[filter] }
  var totals: FriendHistoryPage? { page ?? pages[.all] ?? pages[.sent] ?? pages[.received] }

  func select(_ selection: HistoryFilter) {
    guard selection != filter else { return }
    filter = selection
    problem = nil
    older = false
    loading = page == nil
    request += 1
  }

  func fetchMore() {
    guard !loading else { return }
    older = page?.nextCursor != nil
    loading = true
    problem = nil
    request += 1
  }

  private func publish(_ next: FriendHistoryPage) {
    pages[filter] = next
    if filter == .all, next.nextCursor == nil {
      pages[.sent] = next.filtered(by: .sent)
      pages[.received] = next.filtered(by: .received)
    }
  }

  /// Paging and filter changes cancel the previous task, including any icon work.
  func follow(friendID: String, core: any WhispCoreProtocol, active: Bool) async {
    if request == 0, page == nil, filter == .all, let cached = core.cachedFriendHistory(friendId: friendID) {
      publish(cached)
      loading = false
    }
    let generation = request
    var immediate = loading || generation == 0
    while !Task.isCancelled, generation == request {
      if !immediate {
        guard active else { return }
        do { try await Task.sleep(for: .seconds(5)) } catch { return }
      }
      await update(friendID: friendID, core: core)
      guard active, problem == nil else { return }
      immediate = false
    }
  }

  func update(friendID: String, core: any WhispCoreProtocol) async {
    let generation = request
    let previous = page
    do {
      var next: FriendHistoryPage
      if let previous, !older {
        next = try await core.refreshFriendHistory(friendId: friendID, filter: filter, previous: previous)
      } else {
        next = try await core.friendHistory(friendId: friendID, filter: filter, cursor: previous?.nextCursor)
        if let previous {
          next.entries = previous.entries + next.entries
          next.observedAt = previous.observedAt
        }
      }
      guard !Task.isCancelled, request == generation else { return }
      publish(next)
      problem = nil
      loading = false
      older = false
      if next.entries.contains(where: \.markerPending) {
        let resolved = try await core.historyMedia(friendId: friendID, page: next)
        guard !Task.isCancelled, request == generation else { return }
        publish(resolved)
      }
    } catch {
      guard !Task.isCancelled, request == generation else { return }
      loading = false
      switch error {
      case CoreError.NotFound, CoreError.Unauthorized, CoreError.NotSignedIn, CoreError.AccountChanged:
        pages.removeAll()
      default: break
      }
      if older || page == nil { problem = Problem(error, during: "friendHistory") }
    }
  }
}

/// Receipts arrive newest first. Appending older pages keeps the newest ID
/// stable, even when a run spans two pages. Unopened items always stand alone.
struct HistoryRun: Identifiable {
  let day: Date
  let newest: FriendHistoryEntry
  private(set) var entries: [FriendHistoryEntry]
  var id: String { newest.id }

  static func group(_ entries: [FriendHistoryEntry], calendar: Calendar = .current) -> [Self] {
    var runs: [Self] = []
    for entry in entries {
      let day = calendar.startOfDay(for: entry.sentAt)
      if let last = runs.indices.last, runs[last].day == day,
        runs[last].newest.sentByMe == entry.sentByMe,
        runs[last].newest.openedAt != nil, entry.openedAt != nil
      {
        runs[last].entries.append(entry)
      } else {
        runs.append(Self(day: day, newest: entry, entries: [entry]))
      }
    }
    return runs
  }
}
