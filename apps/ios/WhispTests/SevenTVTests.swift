#if DEBUG
  import Foundation
  import Synchronization
  import Testing

  @testable import Whisp

  @Suite struct SevenTVTests {
    private let id = "01F72M0M2800025C1Q6GVC52P0"

    @Test @MainActor func firstLaunchClaimSurvivesReopeningPreferences() throws {
      let name = "whisp.prefetch.\(UUID().uuidString)"
      let defaults = try #require(UserDefaults(suiteName: name))
      defer { defaults.removePersistentDomain(forName: name) }
      #expect(SevenTV.claimFirstLaunch(in: defaults))
      #expect(!SevenTV.claimFirstLaunch(in: defaults))
      let reopened = try #require(UserDefaults(suiteName: name))
      #expect(!SevenTV.claimFirstLaunch(in: reopened))
    }

    private func item(
      _ id: String, animated: Bool = false, listed: Bool = true, hidden: Bool = false,
      nsfw: Bool = false, deleted: Bool = false
    ) -> String {
      """
      {"id":"\(id)","defaultName":"Cat","deleted":\(deleted),
       "flags":{"animated":\(animated),"publicListed":\(listed),"private":\(hidden),"nsfw":\(nsfw)}}
      """
    }

    private func page(_ items: [String]) throws -> SevenTV.Page {
      try SevenTV.decode(Data("""
        {"data":{"emotes":{"search":{"pageCount":3,"items":[\(items.joined(separator: ","))]}}}}
        """.utf8))
    }

    /// Counts runs of the shared work and whether a run saw its cancellation.
    private final class Runs: Sendable {
      let started = Mutex(0)
      let cancelled = Mutex(0)
    }

    private func work(_ runs: Runs, gate: AsyncStream<Void>) -> @Sendable () async throws -> Int {
      {
        runs.started.withLock { $0 += 1 }
        for await _ in gate { break }
        if Task.isCancelled {
          runs.cancelled.withLock { $0 += 1 }
          throw CancellationError()
        }
        return 7
      }
    }

    @Test func concurrentLoadsOfOneKeyShareOneRun() async throws {
      let flights = SharedFlights<String, Int>()
      let runs = Runs()
      let (gate, open) = AsyncStream<Void>.makeStream()
      async let first = flights.load("tile", work: work(runs, gate: gate))
      async let second = flights.load("tile", work: work(runs, gate: gate))
      // A single yield can leave a late second load waiting forever. Finish the
      // stream even on timeout so a broken coalescer fails the test promptly.
      #expect(await eventually { flights.waiterCount(for: "tile") == 2 })
      open.finish()
      #expect(try await first == 7)
      #expect(try await second == 7)
      #expect(runs.started.withLock { $0 } == 1)
      #expect(flights.running == 0)
    }

    @Test func aLoadEveryCallerLeftStopsAndALaterCallerStartsAgain() async throws {
      let flights = SharedFlights<String, Int>()
      let runs = Runs()
      let (gate, open) = AsyncStream<Void>.makeStream()
      let scrolledAway = Task { try await flights.load("tile", work: work(runs, gate: gate)) }
      #expect(await eventually { runs.started.withLock { $0 } == 1 })
      scrolledAway.cancel()
      // Work can start before the caller installs its cancellation handler. Let
      // cancellation end the stream wait; finish it ourselves only on timeout.
      if !(await eventually { runs.cancelled.withLock { $0 } == 1 }) {
        open.finish()
      }
      await #expect(throws: CancellationError.self) { try await scrolledAway.value }
      #expect(runs.cancelled.withLock { $0 } == 1)
      #expect(flights.running == 0)

      let (again, reopen) = AsyncStream<Void>.makeStream()
      async let later = flights.load("tile", work: work(runs, gate: again))
      reopen.finish()
      #expect(try await later == 7)
      #expect(runs.started.withLock { $0 } == 2)
    }

    @Test func aLoadKeepsRunningWhileAnyCallerWaits() async throws {
      let flights = SharedFlights<String, Int>()
      let runs = Runs()
      let (gate, open) = AsyncStream<Void>.makeStream()
      let leaving = Task { try await flights.load("tile", work: work(runs, gate: gate)) }
      while runs.started.withLock({ $0 }) == 0 { await Task.yield() }
      let staying = Task { try await flights.load("tile", work: work(runs, gate: gate)) }
      #expect(await eventually { flights.waiterCount(for: "tile") == 2 })
      leaving.cancel()
      open.finish()
      #expect(try await staying.value == 7)
      #expect(runs.started.withLock { $0 } == 1)
      #expect(runs.cancelled.withLock { $0 } == 0)
    }

    /// A decode that checks for cancellation between frames, as `Emote.decode` does.
    private final class Decode: Sendable {
      let started = Mutex(false)
      let stopped = Mutex<Bool?>(nil)
      let finish = Mutex(false)

      func run() throws -> Int {
        started.withLock { $0 = true }
        let deadline = ContinuousClock.now + .seconds(10)
        while ContinuousClock.now < deadline {
          if Task.isCancelled {
            stopped.withLock { $0 = true }
            throw CancellationError()
          }
          if finish.withLock({ $0 }) { break }
          usleep(1000)
        }
        stopped.withLock { $0 = false }
        return 7
      }
    }

    @Test func abandoningADecodeStopsItAndASurvivingWaiterStillGetsIt() async throws {
      let flights = SharedFlights<String, Int>()
      let abandoned = Decode()
      let tile = Task {
        try await flights.load("tile") { try await SevenTV.detached(priority: .userInitiated) { try abandoned.run() } }
      }
      while !abandoned.started.withLock({ $0 }) { await Task.yield() }
      tile.cancel()
      await #expect(throws: CancellationError.self) { try await tile.value }
      // The decode itself stopped, not only the wait for it.
      #expect(abandoned.stopped.withLock { $0 } == true)
      #expect(flights.running == 0)

      let shared = Decode()
      let work: @Sendable () async throws -> Int = { try await SevenTV.detached(priority: .userInitiated) { try shared.run() } }
      let leaving = Task { try await flights.load("tile", work: work) }
      while !shared.started.withLock({ $0 }) { await Task.yield() }
      let staying = Task { try await flights.load("tile", work: work) }
      #expect(await eventually { flights.waiterCount(for: "tile") == 2 })
      leaving.cancel()
      shared.finish.withLock { $0 = true }
      #expect(try await staying.value == 7)
      #expect(shared.stopped.withLock { $0 } == false)
    }

    /// Holds every 7TV transfer until the test answers it, and records the ones abandoned.
    private final class HeldTransfers: Sendable {
      private struct State {
        var next = 0
        var started: [String] = []
        var cancelled: [String] = []
        var answers: [String: Data] = [:]
        var waiting: [Int: (key: String, continuation: CheckedContinuation<Data, any Error>)] = [:]
      }
      private let state = Mutex(State())

      var started: [String] { state.withLock { $0.started } }
      var cancelled: [String] { state.withLock { $0.cancelled } }

      /// `search:<query>` for catalog searches, otherwise the emote URL.
      private static func key(_ request: URLRequest) -> String {
        guard let body = request.httpBody,
          let json = try? JSONSerialization.jsonObject(with: body) as? [String: Any],
          let variables = json["variables"] as? [String: Any], let query = variables["query"] as? String
        else { return request.url?.absoluteString ?? "" }
        return "search:" + query
      }

      func transfer(_ request: URLRequest, _ maxBytes: Int) async throws -> Data {
        if request.httpMethod == "HEAD" { return Data() }
        let key = Self.key(request)
        let id = state.withLock { state in
          state.next += 1
          state.started.append(key)
          return state.next
        }
        return try await withTaskCancellationHandler {
          try await withCheckedThrowingContinuation { continuation in
            let now = state.withLock { state -> Result<Data, any Error>? in
              if Task.isCancelled {
                state.cancelled.append(key)
                return .failure(CancellationError())
              }
              if let data = state.answers[key] { return .success(data) }
              state.waiting[id] = (key, continuation)
              return nil
            }
            if let now { continuation.resume(with: now) }
          }
        } onCancel: {
          let waiting = state.withLock { state -> CheckedContinuation<Data, any Error>? in
            guard let held = state.waiting.removeValue(forKey: id) else { return nil }
            state.cancelled.append(held.key)
            return held.continuation
          }
          waiting?.resume(throwing: CancellationError())
        }
      }

      /// Answers held and later transfers of `key`.
      func answer(_ key: String, with data: Data) {
        let held = state.withLock { state in
          state.answers[key] = data
          let held = state.waiting.filter { $0.value.key == key }
          for id in held.keys { state.waiting[id] = nil }
          return held.values.map(\.continuation)
        }
        for continuation in held { continuation.resume(returning: data) }
      }
    }

    private func catalog(_ name: String = "Cat") -> Data {
      Data("""
        {"data":{"emotes":{"search":{"pageCount":1,"items":[{"id":"\(id)","defaultName":"\(name)","deleted":false,
         "flags":{"animated":false,"publicListed":true,"private":false,"nsfw":false}}]}}}}
        """.utf8)
    }

    private func catalog(_ items: [String]) -> Data {
      Data("""
        {"data":{"emotes":{"search":{"pageCount":1,"items":[\(items.joined(separator: ","))]}}}}
        """.utf8)
    }

    /// Waits up to five seconds for `condition`.
    private func eventually(_ condition: @Sendable () -> Bool) async -> Bool {
      let deadline = ContinuousClock.now + .seconds(5)
      while !condition() {
        guard ContinuousClock.now < deadline else { return false }
        try? await Task.sleep(for: .milliseconds(5))
      }
      return true
    }

    private func client(_ held: HeldTransfers) -> (SevenTV, URL) {
      let dir = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
      return (SevenTV(diskDirectory: dir, transfer: held.transfer), dir)
    }

    @Test @MainActor func gridCarriesIncompleteRowsUntilTheFinalPage() {
      #expect(SevenTVPicker.gridCount(32, columns: 5, hasMore: true) == 30)
      #expect(SevenTVPicker.gridCount(64, columns: 5, hasMore: true) == 60)
      #expect(SevenTVPicker.gridCount(64, columns: 5, hasMore: false) == 64)
      #expect(SevenTVPicker.gridCount(64, columns: 9, hasMore: true) == 63)
    }

    @Test @MainActor func aTapPlacesThePreviewImmediatelyAndALateUpgradePreservesEdits() async throws {
      let held = HeldTransfers()
      let (client, dir) = client(held)
      defer { try? FileManager.default.removeItem(at: dir) }
      let bytes = try #require(Data(base64Encoded:
        "UklGRoQAAABXRUJQVlA4WAoAAAACAAAABwAABwAAQU5JTQYAAAD/////AABBTk1GJgAAAAAAAAAAAAcAAAcAAMgAAABWUDhMDgAAAC8HwAEABxAR/Q9ERP8DQU5NRioAAAAAAAAAAAAHAAAHAACQAQAAVlA4TBEAAAAvB8ABAAfQ//73v/+BiOh/AAA="))
      let preview = try Emote.decode(bytes)
      let item = try #require(page([item(id, animated: true)]).emotes.first)
      let first = Stamp(emote: item, preview: preview, client: client)
      let second = Stamp(emote: item, preview: preview, client: client)
      let editor = MarkupEditor()
      editor.stamps = [first, second]
      #expect(first.content == .emote(preview) && held.started.isEmpty)
      let load = Task { await editor.upgrade(first.id, client: client) }
      let removed = Task { await editor.upgrade(second.id, client: client) }
      #expect(await eventually { held.started == [item.url.absoluteString] })
      editor.stamps.removeLast()
      editor.stamps[0].scale = 2
      editor.stamps[0].center = CGPoint(x: 0.25, y: 0.75)
      held.answer(item.url.absoluteString, with: bytes)
      await load.value
      await removed.value
      let full = try #require(client.cachedImage(for: item))
      #expect(editor.stamps.count == 1 && full !== preview)
      #expect(editor.stamps[0].content == .emote(full))
      #expect(editor.stamps[0].scale == 2 && editor.stamps[0].center == CGPoint(x: 0.25, y: 0.75))
      #expect(editor.stamps[0].pending == nil)
    }

    @Test func firstLaunchPrefetchesOnlyThePreviewsThePickerOpensWith() async throws {
      let held = HeldTransfers()
      let (client, dir) = client(held)
      defer { try? FileManager.default.removeItem(at: dir) }
      let bytes = try #require(Data(base64Encoded:
        "UklGRoQAAABXRUJQVlA4WAoAAAACAAAABwAABwAAQU5JTQYAAAD/////AABBTk1GJgAAAAAAAAAAAAcAAAcAAMgAAABWUDhMDgAAAC8HwAEABxAR/Q9ERP8DQU5NRioAAAAAAAAAAAAHAAAHAACQAQAAVlA4TBEAAAAvB8ABAAfQ//73v/+BiOh/AAA="))
      let items = (0..<20).map { item(String(id.dropLast(2)) + String(format: "%02d", $0), animated: true) }
      let emotes = try page(items).emotes
      #expect(emotes.count == 20)
      held.answer("search:", with: catalog(items))
      for emote in emotes {
        for url in emote.previewRenditions + [emote.url] { held.answer(url.absoluteString, with: bytes) }
      }

      await client.prefetchPopularPreviews()

      #expect(client.cachedSearch("", page: 1)?.emotes == emotes)
      #expect(emotes.map { client.cachedPreview(for: $0) != nil } == (0..<20).map { $0 < 16 })
      #expect(emotes.allSatisfy { client.cachedImage(for: $0) == nil })
    }

    @Test func aSearchEveryCallerLeftCancelsItsRequestAndALaterSearchStartsAgain() async throws {
      let held = HeldTransfers()
      let (client, dir) = client(held)
      defer { try? FileManager.default.removeItem(at: dir) }
      let leaving = Task { try await client.search("cat", page: 1) }
      #expect(await eventually { held.started == ["search:cat"] })
      leaving.cancel()
      let cancelled = await eventually { held.cancelled == ["search:cat"] }
      #expect(cancelled, "the abandoned request is cancelled, not left running")
      // A later search starts a fresh request instead of joining the abandoned one.
      let later = Task { try await client.search("cat", page: 1) }
      #expect(await eventually { held.started.count == 2 })
      held.answer("search:cat", with: catalog())
      if cancelled {
        await #expect(throws: CancellationError.self) { try await leaving.value }
      }
      #expect(try await later.value.emotes.map(\.name) == ["Cat"])
    }

    @Test func aSearchKeepsItsRequestWhileAnyCallerWaits() async throws {
      let held = HeldTransfers()
      let (client, dir) = client(held)
      defer { try? FileManager.default.removeItem(at: dir) }
      let leaving = Task { try await client.search("cat", page: 1) }
      #expect(await eventually { !held.started.isEmpty })
      let staying = Task { try await client.search("cat", page: 1) }
      // Let the second caller join before the first leaves.
      try await Task.sleep(for: .milliseconds(20))
      leaving.cancel()
      try await Task.sleep(for: .milliseconds(20))
      #expect(held.cancelled.isEmpty)
      held.answer("search:cat", with: catalog())
      #expect(try await staying.value.emotes.map(\.name) == ["Cat"])
      #expect(held.started == ["search:cat"])
    }

    @Test func aSearchWhoseCallerAlreadyLeftStartsNoRequest() async throws {
      let held = HeldTransfers()
      let (client, dir) = client(held)
      defer { try? FileManager.default.removeItem(at: dir) }
      for query in ["", "cat"] {
        let left = Task {
          while !Task.isCancelled { await Task.yield() }
          return try await client.search(query, page: 1)
        }
        left.cancel()
        try await Task.sleep(for: .milliseconds(50))
        let started = held.started
        // Ends a request that should never have started, instead of waiting on it forever.
        held.answer("search:\(query)", with: catalog())
        await #expect(throws: CancellationError.self) { try await left.value }
        #expect(started.isEmpty)
      }
    }

    @Test func aStaleCatalogShowsAtOnceAndRevalidatesOnceAfterItsCallersLeave() async throws {
      let held = HeldTransfers()
      let (client, dir) = client(held)
      defer { try? FileManager.default.removeItem(at: dir) }
      let file = dir.appending(path: "catalog_top_p1.json")
      try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
      try catalog("Stale").write(to: file)
      try FileManager.default.setAttributes(
        [.modificationDate: Date().addingTimeInterval(-60 * 60)], ofItemAtPath: file.path(percentEncoded: false))
      async let first = client.search("", page: 1)
      async let second = client.search("", page: 1)
      #expect(try await first.emotes.map(\.name) == ["Stale"])
      #expect(try await second.emotes.map(\.name) == ["Stale"])
      #expect(await eventually { held.started == ["search:"] })
      try await Task.sleep(for: .milliseconds(50))
      #expect(held.started == ["search:"], "concurrent stale reads share one revalidation")
      held.answer("search:", with: catalog("Fresh"))
      #expect(await eventually { client.cachedSearch("", page: 1)?.emotes.map(\.name) == ["Fresh"] })
      #expect(held.cancelled.isEmpty)
    }

    @Test func preservesAnimationAndCollapsesDuplicates() throws {
      let result = try page([item(id, animated: true), item(id)])
      #expect(result.pageCount == 3)
      #expect(result.emotes.map(\.name) == ["Cat"])
      #expect(result.emotes.first?.url.absoluteString == "https://cdn.7tv.app/emote/\(id)/3x.webp")
      #expect(result.emotes.first?.renditions.map(\.lastPathComponent) == ["3x.webp", "2x.webp", "1x.webp"])
      #expect(try page([item(id)]).emotes.first?.url.lastPathComponent == "4x.webp")
    }

    @Test func selectsSmallPreviewsWithoutSacrificingExportResolution() throws {
      let images = """
        "images":[
          {"scale":4,"width":512,"height":512,"frameCount":1,"size":65000,"mime":"image/webp"},
          {"scale":2,"width":128,"height":128,"frameCount":1,"size":8000,"mime":"image/webp"}
        ]
        """
      let result = try page(["{\(images)," + item(id).dropFirst()])
      let emote = try #require(result.emotes.first)
      #expect(emote.previewRenditions.first?.lastPathComponent == "2x.webp")
      #expect(emote.renditions.first?.lastPathComponent == "4x.webp")
    }

    @Test(arguments: [(90_000, ["2x.webp", "1x.webp"]), (90_001, ["1x.webp", "2x.webp"])])
    func animatedPreviewsPreferASmall2x(size: Int, previews: [String]) throws {
      let images = [(3, 2_000_000), (2, size), (1, 4000)].map { scale, bytes in
        #"{"scale":\#(scale),"width":64,"height":64,"frameCount":10,"size":\#(bytes),"mime":"image/webp"}"#
      }
      let result = try page([#"{"images":[\#(images.joined(separator: ","))],"# + item(id, animated: true).dropFirst()])
      let emote = try #require(result.emotes.first)
      #expect(emote.renditions.map(\.lastPathComponent) == ["2x.webp", "1x.webp"], "3x is over the byte limit")
      #expect(emote.previewRenditions.map(\.lastPathComponent) == previews)
    }

    @Test func rejectsIneligibleEmotesAndUnsafePaths() throws {
      let result = try page([
        item(id, listed: false), item(id, hidden: true), item(id, nsfw: true), item(id, deleted: true),
        item("../example.org"), item(id + "?"),
      ])
      #expect(result.emotes.isEmpty)
    }

    @Test func apiFailureIsNotAnEmptySearch() throws {
      #expect(throws: DecodingError.self) { try SevenTV.decode(Data(#"{"data":null}"#.utf8)) }
      #expect(try page([]).emotes.isEmpty)
    }
  }
#endif
