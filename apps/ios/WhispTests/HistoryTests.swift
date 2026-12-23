import Foundation
import Synchronization
import Testing
import WhispCore

@testable import Whisp

private final class HistoryCore: StubCore, @unchecked Sendable {
  let now = Date()
  let requests = Mutex<[String?]>([])
  let releaseRefresh = AsyncStream<Void>.makeStream()
  let releaseMedia = AsyncStream<Void>.makeStream()

  override func cachedFriendHistory(friendId: String) -> FriendHistoryPage? {
    FriendHistoryPage(sent: 1, received: 0, entries: [
      FriendHistoryEntry(id: "latest", sentByMe: true, sentAt: now, openedAt: nil)
    ], nextCursor: "older", observedAt: now)
  }

  override func refreshFriendHistory(friendId: String, filter: HistoryFilter, previous: FriendHistoryPage) async throws -> FriendHistoryPage {
    for await _ in releaseRefresh.stream { break }
    var page = previous
    page.entries[0].openedAt = now
    page.entries[0].markerPending = true
    return page
  }

  override func historyMedia(friendId: String, page: FriendHistoryPage) async throws -> FriendHistoryPage {
    for await _ in releaseMedia.stream { break }
    var result = page
    result.entries[0].mediaKind = .video
    result.entries[0].markerPending = false
    return result
  }

  override func friendHistory(friendId: String, filter: HistoryFilter, cursor: String?) async throws -> FriendHistoryPage {
    requests.withLock { $0.append(cursor) }
    let entry = FriendHistoryEntry(id: "first", sentByMe: false, sentAt: now.addingTimeInterval(-60), openedAt: nil)
    return FriendHistoryPage(sent: 1, received: 1, entries: [entry], nextCursor: nil)
  }
}

@Suite @MainActor struct HistoryTests {
  @Test func runsRespectLocalDaysDirectionAndUnopenedReceipts() throws {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = try #require(TimeZone(secondsFromGMT: -21_600))
    let midnight = calendar.startOfDay(for: Date())
    func receipt(_ minute: Int, sent: Bool = true, opened: Bool = true) -> FriendHistoryEntry {
      let date = midnight.addingTimeInterval(Double(minute * 60))
      return FriendHistoryEntry(id: String(minute), sentByMe: sent, sentAt: date, openedAt: opened ? date : nil)
    }
    let items = [receipt(6), receipt(5), receipt(4, opened: false), receipt(3, opened: false),
      receipt(2, sent: false), receipt(1), receipt(0), receipt(-1)]
    let runs = HistoryRun.group(items, calendar: calendar)
    #expect(runs.map(\.id) == ["6", "4", "3", "2", "1", "-1"])
    #expect(runs.flatMap(\.entries) == items)
    #expect(HistoryRun.group(Array(items.prefix(1)), calendar: calendar).first?.id == runs.first?.id)
  }

  @Test func reopeningShowsCachedRowsThenStatusThenIcons() async throws {
    let model = HistoryModel()
    let core = HistoryCore()
    let load = Task { await model.follow(friendID: "a", core: core, active: false) }
    defer { load.cancel() }
    try await waitUntil { model.page != nil }
    #expect(!model.loading)
    #expect(model.page?.entries.first?.openedAt == nil)
    core.releaseRefresh.continuation.yield(())
    try await waitUntil { model.page?.entries.first?.openedAt != nil }
    #expect(model.page?.entries.first?.mediaKind == nil)
    core.releaseMedia.continuation.yield(())
    await load.value
    #expect(model.page?.entries.first?.mediaKind == .video)
    model.fetchMore()
    model.fetchMore()
    await model.update(friendID: "a", core: core)
    #expect(core.requests.withLock { $0 } == ["older"])
    #expect(model.page?.entries.map(\.id) == ["latest", "first"])
    #expect(model.page?.observedAt == core.now)
    model.select(.received)
    #expect(model.page?.entries.map(\.id) == ["first"])
  }

  @Test func lateIconsCannotOverwriteAnotherFilter() async throws {
    let model = HistoryModel()
    let core = HistoryCore()
    core.releaseRefresh.continuation.yield(())
    let load = Task { await model.follow(friendID: "a", core: core, active: false) }
    defer { load.cancel() }
    try await waitUntil { model.page?.entries.first?.markerPending == true }
    model.select(.received)
    await model.update(friendID: "a", core: core)
    core.releaseMedia.continuation.yield(())
    await load.value
    #expect(model.page?.entries.map(\.id) == ["first"])
  }
}
