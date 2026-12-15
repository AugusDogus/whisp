#if DEBUG
  import Foundation
  import ImageIO
  import SwiftUI
  import Synchronization

  /// Anonymous requests to 7TV only. Never pass the whisp session or the capture to this client.
  /// Network transfers and WebP decoding run concurrently off any actor; only tiny cache/in-flight
  /// maps synchronize briefly under a mutex.
  final class SevenTV: @unchecked Sendable {
    static let shared = SevenTV()
    static let previewCount = 16

    /// Claim before starting work so other windows and future launches skip it.
    /// A first launch offline falls back to the picker's normal on-demand load.
    @MainActor static func claimFirstLaunch(in defaults: UserDefaults) -> Bool {
      let key = "whisp.stickers.prefetchAttempted"
      guard !defaults.bool(forKey: key) else { return false }
      defaults.set(true, forKey: key)
      return true
    }

    func prefetchPopularPreviews() async {
      guard let page = try? await search("", page: 1) else { return }
      await prefetchPreviews(Array(page.stickers.prefix(Self.previewCount)))
    }

    private static let maxResponseBytes = 1_048_576
    private static let searchMemoryTTL: TimeInterval = 5 * 60
    private static let catalogDiskTTL: TimeInterval = 15 * 60
    private static let emoteDiskRetention: TimeInterval = 7 * 24 * 60 * 60
    private static let maxDiskBytes: Int64 = 64 * 1024 * 1024

    /// Every catalog and emote transfer. Tests pass one that holds or counts transfers.
    private let transfer: @Sendable (URLRequest, Int) async throws -> Data
    private let images = NSCache<NSString, Emote>()
    private let disk: SevenTVDiskCache
    private let decodeGate = AsyncGate(limit: min(6, ProcessInfo.processInfo.activeProcessorCount))

    private struct SearchKey: Hashable {
      let query: String
      let page: Int
    }

    private struct CachedPage {
      let page: Page
      let storedAt: Date
    }

    private struct State {
      var pages: [SearchKey: CachedPage] = [:]
      var cdnPreconnected = false
    }

    private let state = Mutex(State())
    private let searchLoads = SharedFlights<SearchKey, Page>()
    private let imageLoads = SharedFlights<String, Emote>()

    init(
      diskDirectory: URL = URL.cachesDirectory.appending(path: "seven-tv", directoryHint: .isDirectory),
      transfer: (@Sendable (URLRequest, Int) async throws -> Data)? = nil
    ) {
      if let transfer {
        self.transfer = transfer
      } else {
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.urlCache = nil
        config.timeoutIntervalForRequest = 10
        config.httpMaximumConnectionsPerHost = 12
        let transport = ChunkedHTTPTransport(configuration: config)
        self.transfer = { request, maxBytes in try await transport.fetch(request, maxBytes: maxBytes) }
      }
      disk = SevenTVDiskCache(directory: diskDirectory, maxBytes: Self.maxDiskBytes, retention: Self.emoteDiskRetention)
      images.totalCostLimit = 64 * 1024 * 1024
      Task.detached(priority: .background) { [disk] in disk.pruneIfNeeded() }
    }

    struct Sticker: Identifiable, Sendable {
      let id: String
      let name: String
      let url: URL
      let animated: Bool
      /// Pre-filtered renditions that fit the pixel & byte budget (derived from GQL `images` metadata when available).
      let renditions: [URL]
      /// Lighter rendition order for 64pt picker grid tiles.
      let previewRenditions: [URL]

      init(
        id: String, name: String, url: URL, animated: Bool,
        renditions: [URL]? = nil, previewRenditions: [URL]? = nil
      ) {
        self.id = id
        self.name = name
        self.url = url
        self.animated = animated
        if let renditions, !renditions.isEmpty {
          self.renditions = renditions
        } else if animated {
          let directory = url.deletingLastPathComponent()
          self.renditions = [url, directory.appending(path: "2x.webp"), directory.appending(path: "1x.webp")]
        } else {
          self.renditions = [url]
        }
        if let previewRenditions, !previewRenditions.isEmpty {
          self.previewRenditions = previewRenditions
        } else if animated {
          let directory = url.deletingLastPathComponent()
          self.previewRenditions = [directory.appending(path: "1x.webp"), directory.appending(path: "2x.webp")]
        } else {
          let directory = url.deletingLastPathComponent()
          self.previewRenditions = [directory.appending(path: "2x.webp"), url]
        }
      }
    }

    struct Page: Sendable {
      let stickers: [Sticker]
      let pageCount: Int
    }

    private struct Response: Decodable {
      struct Data: Decodable {
        struct Emotes: Decodable {
          struct Search: Decodable {
            struct Item: Decodable {
              struct Flags: Decodable {
                let publicListed, `private`, nsfw, animated: Bool
              }
              struct ImageMeta: Decodable {
                let scale: Int
                let width: Int
                let height: Int
                let frameCount: Int
                let size: Int
                let mime: String
              }
              let id, defaultName: String
              let deleted: Bool
              let flags: Flags
              let images: [ImageMeta]?
            }
            let pageCount: Int
            let items: [Item]
          }
          let search: Search
        }
        let emotes: Emotes
      }
      let data: Data
    }

    static func decode(_ data: Data) throws -> Page {
      let search = try JSONDecoder().decode(Response.self, from: data).data.emotes.search
      var seen = Set<String>()
      var stickers: [Sticker] = []
      stickers.reserveCapacity(search.items.count)
      for item in search.items {
        guard item.flags.publicListed, !item.deleted, !item.flags.private, !item.flags.nsfw,
          item.id.wholeMatch(of: /[0-9A-HJKMNP-TV-Z]{26}/) != nil, seen.insert(item.id).inserted
        else { continue }
        let base = "https://cdn.7tv.app/emote/\(item.id)/"
        let file = item.flags.animated ? "3x.webp" : "4x.webp"
        guard let url = URL(string: base + file) else { continue }

        var renditions: [URL]?
        var previewRenditions: [URL]?
        if let meta = item.images, !meta.isEmpty {
          let webps = meta.filter {
            $0.mime == "image/webp" && (item.flags.animated ? $0.frameCount > 1 : $0.frameCount == 1)
          }
          let fits: (Response.Data.Emotes.Search.Item.ImageMeta) -> Bool = { img in
            (1...512).contains(img.width) && (1...512).contains(img.height)
              && (1...360).contains(img.frameCount)
              && img.width * img.height * img.frameCount <= Emote.maxPixelBudget
              && img.size > 0 && img.size <= maxResponseBytes
          }
          if item.flags.animated {
            let fullScales = [3, 2, 1].filter { s in
              guard let m = webps.first(where: { $0.scale == s }) else { return false }
              return fits(m)
            }
            if !fullScales.isEmpty {
              renditions = fullScales.compactMap { URL(string: "\(base)\($0)x.webp") }
            }
            // Picker tile (64pt): pick 2x when small enough, else 1x so grid loads 4x lighter.
            let m2 = webps.first(where: { $0.scale == 2 })
            let prefer2x = m2.map { fits($0) && $0.size <= 90_000 && $0.width * $0.height * $0.frameCount <= 512_000 } ?? false
            let previewOrder = prefer2x ? [2, 1] : [1, 2]
            let eligiblePreview = previewOrder.filter { s in
              webps.first(where: { $0.scale == s }).map(fits) ?? false
            }
            if !eligiblePreview.isEmpty {
              previewRenditions = eligiblePreview.compactMap { URL(string: "\(base)\($0)x.webp") }
            }
          } else {
            let fullScales = [4, 3, 2, 1].filter { s in
              webps.first(where: { $0.scale == s }).map(fits) ?? false
            }
            if !fullScales.isEmpty {
              renditions = fullScales.compactMap { URL(string: "\(base)\($0)x.webp") }
            }
            let previewScales = [2, 4, 1].filter { s in
              webps.first(where: { $0.scale == s }).map(fits) ?? false
            }
            if !previewScales.isEmpty {
              previewRenditions = previewScales.compactMap { URL(string: "\(base)\($0)x.webp") }
            }
          }
        }
        stickers.append(
          Sticker(
            id: item.id, name: item.defaultName, url: url, animated: item.flags.animated,
            renditions: renditions, previewRenditions: previewRenditions))
      }
      return Page(stickers: stickers, pageCount: search.pageCount)
    }

    private func remember(_ page: Page, for key: SearchKey) {
      state.withLock { state in
        let now = Date()
        state.pages = state.pages.filter { now.timeIntervalSince($0.value.storedAt) < Self.searchMemoryTTL }
        state.pages[key] = CachedPage(page: page, storedAt: now)
        if state.pages.count > 32, let oldest = state.pages.min(by: { $0.value.storedAt < $1.value.storedAt }) {
          state.pages.removeValue(forKey: oldest.key)
        }
      }
    }

    func cachedSearch(_ query: String, page: Int) -> Page? {
      let key = SearchKey(query: query, page: page)
      let now = Date()
      return state.withLock { s -> Page? in
        guard let cached = s.pages[key], now.timeIntervalSince(cached.storedAt) < Self.searchMemoryTTL else {
          return nil
        }
        return cached.page
      }
    }

    func cachedImage(for sticker: Sticker) -> Emote? {
      images.object(forKey: sticker.id as NSString)
    }

    func cachedPreview(for sticker: Sticker) -> Emote? {
      if let full = cachedImage(for: sticker) { return full }
      for url in sticker.previewRenditions {
        if let hit = images.object(forKey: url.absoluteString as NSString) { return hit }
      }
      return nil
    }

    func search(_ query: String, page: Int) async throws -> Page {
      let key = SearchKey(query: query, page: page)
      if let mem = cachedSearch(query, page: page) { return mem }

      // Anonymous default catalog (empty query, page 1) is persisted on disk across launches.
      if query.isEmpty && page == 1 {
        if let diskResult = await Task.detached(priority: .userInitiated, operation: { [disk] in
          disk.readCatalog(ttl: Self.catalogDiskTTL)
        }).value, let decoded = try? Self.decode(diskResult.data) {
          remember(decoded, for: key)
          if diskResult.stale {
            // Revalidates even once every caller left, sharing any request already running.
            Task.detached(priority: .utility) { [self] in _ = try? await loadSearch(key) }
          }
          return decoded
        }
      }
      // A caller that left while reading the disk starts no request.
      try Task.checkCancellation()
      return try await loadSearch(key)
    }

    /// One request per key for every caller, cancelled once the last one leaves (`SharedFlights`).
    private func loadSearch(_ key: SearchKey) async throws -> Page {
      try await searchLoads.load(key) { try await self.fetchSearchFromNetwork(query: key.query, page: key.page) }
    }

    private func preconnectCDNIfNeeded() {
      let shouldConnect = state.withLock { s -> Bool in
        guard !s.cdnPreconnected else { return false }
        s.cdnPreconnected = true
        return true
      }
      guard shouldConnect, let cdn = URL(string: "https://cdn.7tv.app/") else { return }
      var head = URLRequest(url: cdn)
      head.httpMethod = "HEAD"
      Task.detached(priority: .utility) { [transfer] in _ = try? await transfer(head, 4096) }
    }

    private func fetchSearchFromNetwork(query: String, page: Int) async throws -> Page {
      preconnectCDNIfNeeded()
      guard let url = URL(string: "https://api.7tv.app/v4/gql") else { throw URLError(.badURL) }
      var request = URLRequest(url: url)
      request.httpMethod = "POST"
      request.setValue("application/json", forHTTPHeaderField: "Content-Type")
      let document = """
      query Stickers($query: String, $page: Int!) {
        emotes {
          search(query: $query, page: $page, perPage: 32, sort: {sortBy: TOP_ALL_TIME, order: DESCENDING}, filters: {nsfw: false}) {
            pageCount
            items {
              id defaultName deleted
              flags { publicListed private nsfw animated }
              images { scale width height frameCount size mime }
            }
          }
        }
      }
      """
      request.httpBody = try JSONSerialization.data(withJSONObject: [
        "query": document, "variables": ["query": query, "page": page],
      ])
      let data = try await transfer(request, Self.maxResponseBytes)
      let decoded = try Self.decode(data)
      let key = SearchKey(query: query, page: page)
      remember(decoded, for: key)
      if query.isEmpty && page == 1 {
        Task.detached(priority: .utility) { [disk] in disk.writeCatalog(data) }
      }
      return decoded
    }

    /// Full-resolution sticker for canvas placement and export.
    func image(_ sticker: Sticker) async throws -> Emote {
      try await load(cacheKey: sticker.id, renditions: sticker.renditions, animated: sticker.animated, id: sticker.id)
    }

    /// Lighter rendition for 64pt picker tiles; reuses full-res cache if already present.
    func preview(_ sticker: Sticker) async throws -> Emote {
      if let full = cachedImage(for: sticker) { return full }
      let key = (sticker.previewRenditions.first ?? sticker.url).absoluteString
      return try await load(cacheKey: key, renditions: sticker.previewRenditions, animated: sticker.animated, id: sticker.id)
    }

    /// Every caller of one key shares one fetch and decode (`SharedFlights`).
    private func load(cacheKey: String, renditions: [URL], animated: Bool, id: String) async throws -> Emote {
      if let cached = images.object(forKey: cacheKey as NSString) { return cached }
      return try await imageLoads.load(cacheKey) {
        try await self.fetchAndDecode(cacheKey: cacheKey, renditions: renditions, animated: animated, id: id)
      }
    }

    private func fetchAndDecode(cacheKey: String, renditions: [URL], animated: Bool, id: String) async throws -> Emote {
      // Try each quality in order. A cached preview must not displace a better export rendition.
      for url in renditions {
        try Task.checkCancellation()
        let diskKey = Self.diskKey(id: id, file: url.lastPathComponent)
        if let data = await Task.detached(priority: .userInitiated, operation: { [disk] in
          disk.readEmote(key: diskKey)
        }).value {
          if let decoded = try? await decodeConcurrent(data), decoded.animated == animated {
            images.setObject(decoded, forKey: cacheKey as NSString, cost: decoded.byteCount)
            return decoded
          }
        }
        // Nothing usable on disk: once every caller left, request nothing.
        try Task.checkCancellation()
        do {
          let data = try await transfer(URLRequest(url: url), Self.maxResponseBytes)
          try Task.checkCancellation()
          let decoded = try await decodeConcurrent(data)
          guard decoded.animated == animated else { continue }
          images.setObject(decoded, forKey: cacheKey as NSString, cost: decoded.byteCount)
          Task.detached(priority: .utility) { [disk] in disk.writeEmote(key: diskKey, data: data) }
          return decoded
        } catch let error as URLError where [.cannotDecodeContentData, .dataLengthExceedsMaximum].contains(error.code) {
          continue
        }
      }
      throw URLError(.cannotDecodeContentData)
    }

    private func decodeConcurrent(_ data: Data) async throws -> Emote {
      await decodeGate.acquire()
      defer { Task { await decodeGate.release() } }
      // A load abandoned while it queued for the gate (fast scrolling) decodes nothing.
      try Task.checkCancellation()
      return try await Self.detached(priority: .userInitiated) { try Emote.decode(data) }
    }

    /// Runs `work` on its own task, off the caller's executor, and cancels it with the
    /// caller: a detached task does not inherit cancellation, and `Emote.decode` checks
    /// between frames. Returns once `work` has stopped, so a decode slot is never reused early.
    static func detached<T: Sendable>(
      priority: TaskPriority, _ work: @escaping @Sendable () throws -> T
    ) async throws -> T {
      let task = Task.detached(priority: priority, operation: work)
      return try await withTaskCancellationHandler {
        try await task.value
      } onCancel: {
        task.cancel()
      }
    }

    func prefetchPreviews(_ stickers: [Sticker]) async {
      await withTaskGroup(of: Void.self) { group in
        for sticker in stickers where cachedPreview(for: sticker) == nil {
          group.addTask(priority: .utility) { _ = try? await self.preview(sticker) }
        }
      }
    }

    /// Clears only in-memory caches (keeping device disk cache intact — simulates fresh app launch).
    func clearMemoryCache() {
      images.removeAllObjects()
      state.withLock {
        $0.pages.removeAll()
      }
    }

    /// Clears both memory and device disk caches (simulates cold first install).
    func clearAllCaches() {
      clearMemoryCache()
      disk.clearAll()
    }

    private static func diskKey(id: String, file: String) -> String {
      "em_\(id)_\(file)"
    }
  }

  /// One in-flight load per key, shared by every caller that asks while it runs
  /// (picker tiles, the canvas, prefetch). The work runs in its own task and is
  /// cancelled once its last caller leaves (a tile scrolled away, the picker
  /// closed), so abandoned loads stop instead of running on; a later caller then
  /// starts a fresh load. A caller that leaves while others still wait keeps
  /// waiting for the shared result, which costs nothing extra.
  final class SharedFlights<Key: Hashable & Sendable, Value: Sendable>: Sendable {
    private struct Flight {
      let id: Int
      let task: Task<Value, any Error>
      var waiters: Int
    }

    private struct Flights {
      var next = 0
      var running: [Key: Flight] = [:]
    }

    /// Leaves its flight at most once, on cancellation or on return.
    private final class Waiter: Sendable {
      let left = Mutex(false)
    }

    private let flights = Mutex(Flights())

    /// Loads currently running, for tests.
    var running: Int { flights.withLock { $0.running.count } }

    func load(_ key: Key, work: @escaping @Sendable () async throws -> Value) async throws -> Value {
      let waiter = Waiter()
      let (id, task) = flights.withLock { state -> (Int, Task<Value, any Error>) in
        if var flight = state.running[key] {
          flight.waiters += 1
          state.running[key] = flight
          return (flight.id, flight.task)
        }
        state.next += 1
        let id = state.next
        let task = Task<Value, any Error> {
          defer { self.finish(key, id: id) }
          return try await work()
        }
        state.running[key] = Flight(id: id, task: task, waiters: 1)
        return (id, task)
      }
      defer { leave(key, id: id, waiter: waiter) }
      return try await withTaskCancellationHandler {
        try await task.value
      } onCancel: {
        leave(key, id: id, waiter: waiter)
      }
    }

    private func leave(_ key: Key, id: Int, waiter: Waiter) {
      guard waiter.left.withLock({ left in defer { left = true }; return !left }) else { return }
      let abandoned = flights.withLock { state -> Task<Value, any Error>? in
        guard var flight = state.running[key], flight.id == id else { return nil }
        flight.waiters -= 1
        guard flight.waiters == 0 else {
          state.running[key] = flight
          return nil
        }
        state.running[key] = nil
        return flight.task
      }
      abandoned?.cancel()
    }

    private func finish(_ key: Key, id: Int) {
      flights.withLock { state in
        if state.running[key]?.id == id { state.running[key] = nil }
      }
    }
  }

  /// Bounds concurrent CPU-heavy WebP decodes so we saturate cores without thread explosion.
  private actor AsyncGate {
    private var available: Int
    private var waiters: [CheckedContinuation<Void, Never>] = []

    init(limit: Int) { available = max(1, limit) }

    func acquire() async {
      if available > 0 {
        available -= 1
        return
      }
      await withCheckedContinuation { waiters.append($0) }
    }

    func release() {
      if !waiters.isEmpty {
        waiters.removeFirst().resume()
      } else {
        available += 1
      }
    }
  }

  /// Chunked HTTP fetcher using URLSessionDataDelegate: no byte-by-byte async iteration,
  /// strict response size enforcement on chunks, no redirects, no cookies.
  private final class ChunkedHTTPTransport: Sendable {
    private let session: URLSession
    private let delegate = Delegate()
    private struct ActiveTask {
      let expectedURL: URL?
      let maxBytes: Int
      var data: Data
      let continuation: CheckedContinuation<Data, any Error>
    }
    deinit { session.invalidateAndCancel() }

    init(configuration: URLSessionConfiguration) {
      let queue = OperationQueue()
      queue.name = "whisp.seventv.http"
      queue.maxConcurrentOperationCount = 1
      session = URLSession(configuration: configuration, delegate: delegate, delegateQueue: queue)
    }

    func fetch(_ request: URLRequest, maxBytes: Int) async throws -> Data {
      let dataTask = session.dataTask(with: request)
      return try await withTaskCancellationHandler {
        try await withCheckedThrowingContinuation { continuation in
          delegate.tasks.withLock {
            $0[dataTask.taskIdentifier] = ActiveTask(
              expectedURL: request.url, maxBytes: maxBytes, data: Data(), continuation: continuation)
          }
          if Task.isCancelled {
            let active = delegate.tasks.withLock { $0.removeValue(forKey: dataTask.taskIdentifier) }
            active?.continuation.resume(throwing: CancellationError())
          } else {
            dataTask.resume()
          }
        }
      } onCancel: {
        let active = delegate.tasks.withLock { $0.removeValue(forKey: dataTask.taskIdentifier) }
        dataTask.cancel()
        active?.continuation.resume(throwing: CancellationError())
      }
    }

    // URLSession retains its delegate. Keeping it separate lets the owner invalidate the session.
    private final class Delegate: NSObject, URLSessionDataDelegate {
      let tasks = Mutex<[Int: ActiveTask]>([:])

      func urlSession(
        _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void
      ) {
        // Never follow redirects off 7TV's host.
        completionHandler(nil)
      }

      func urlSession(
        _ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
      ) {
        let error: URLError? = tasks.withLock { map -> URLError? in
          guard let active = map[dataTask.taskIdentifier] else { return nil }
          guard let http = response as? HTTPURLResponse, http.statusCode == 200, http.url == active.expectedURL else {
            return URLError(.badServerResponse)
          }
          if http.expectedContentLength > Int64(active.maxBytes) {
            return URLError(.dataLengthExceedsMaximum)
          }
          if http.expectedContentLength > 0 {
            map[dataTask.taskIdentifier]?.data.reserveCapacity(Int(http.expectedContentLength))
          }
          return nil
        }
        if let error {
          let active = tasks.withLock { $0.removeValue(forKey: dataTask.taskIdentifier) }
          completionHandler(.cancel)
          active?.continuation.resume(throwing: error)
        } else {
          completionHandler(.allow)
        }
      }

      func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive chunk: Data) {
        let overflowed = tasks.withLock { map -> ActiveTask? in
          guard let active = map[dataTask.taskIdentifier] else { return nil }
          if active.data.count + chunk.count > active.maxBytes {
            return map.removeValue(forKey: dataTask.taskIdentifier)
          }
          map[dataTask.taskIdentifier]?.data.append(chunk)
          return nil
        }
        if let active = overflowed {
          dataTask.cancel()
          active.continuation.resume(throwing: URLError(.dataLengthExceedsMaximum))
        }
      }

      func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: (any Error)?) {
        guard let active = tasks.withLock({ $0.removeValue(forKey: task.taskIdentifier) }) else { return }
        if let error {
          active.continuation.resume(throwing: error)
        } else {
          active.continuation.resume(returning: active.data)
        }
      }
    }
  }

  /// Bounded LRU disk cache in `Caches/seven-tv` for public 7TV CDN emotes & top catalog only.
  private final class SevenTVDiskCache: @unchecked Sendable {
    let directory: URL
    private let maxBytes: Int64
    private let retention: TimeInterval
    private let writeCounter = Mutex(0)
    private static let catalogFile = "catalog_top_p1.json"

    init(directory: URL, maxBytes: Int64, retention: TimeInterval) {
      self.directory = directory
      self.maxBytes = maxBytes
      self.retention = retention
    }

    func readCatalog(ttl: TimeInterval) -> (data: Data, stale: Bool)? {
      let file = directory.appending(path: Self.catalogFile)
      guard let values = try? file.resourceValues(forKeys: [.contentModificationDateKey]),
        let modified = values.contentModificationDate,
        let data = try? Data(contentsOf: file, options: .mappedIfSafe)
      else { return nil }
      let age = Date().timeIntervalSince(modified)
      if age > retention { return nil }
      return (data, age > ttl)
    }

    func writeCatalog(_ data: Data) {
      writeAtomically(file: directory.appending(path: Self.catalogFile), data: data)
    }

    func readEmote(key: String) -> Data? {
      let file = directory.appending(path: key)
      guard let data = try? Data(contentsOf: file, options: .mappedIfSafe) else { return nil }
      // Touch mtime lazily only if older than 1 day to avoid unnecessary metadata writes on every hit.
      if let modified = (try? file.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate,
        Date().timeIntervalSince(modified) > 86_400
      {
        try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: file.path(percentEncoded: false))
      }
      return data
    }

    func writeEmote(key: String, data: Data) {
      writeAtomically(file: directory.appending(path: key), data: data)
      let count = writeCounter.withLock { c -> Int in c += 1; return c }
      if count % 24 == 0 { pruneIfNeeded() }
    }

    func clearAll() {
      try? FileManager.default.removeItem(at: directory)
    }

    func pruneIfNeeded() {
      let fm = FileManager.default
      let keys: Set<URLResourceKey> = [.contentModificationDateKey, .fileSizeKey]
      guard let files = try? fm.contentsOfDirectory(at: directory, includingPropertiesForKeys: Array(keys)) else { return }
      let now = Date()
      var entries: [(url: URL, modified: Date, size: Int64)] = []
      var total: Int64 = 0
      for file in files {
        guard let values = try? file.resourceValues(forKeys: keys),
          let modified = values.contentModificationDate,
          let size = values.fileSize
        else { continue }
        if now.timeIntervalSince(modified) > retention {
          try? fm.removeItem(at: file)
          continue
        }
        entries.append((file, modified, Int64(size)))
        total += Int64(size)
      }
      guard total > maxBytes else { return }
      entries.sort { $0.modified < $1.modified }
      let target = (maxBytes * 3) / 4
      for entry in entries where total > target {
        try? fm.removeItem(at: entry.url)
        total -= entry.size
      }
    }

    private func writeAtomically(file: URL, data: Data) {
      let fm = FileManager.default
      if !fm.fileExists(atPath: directory.path(percentEncoded: false)) {
        try? fm.createDirectory(at: directory, withIntermediateDirectories: true)
      }
      try? data.write(to: file, options: .atomic)
    }
  }

  struct SevenTVPicker: View {
    let onPick: (Emote) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""

    var body: some View {
      NavigationStack {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        Results(query: term) { image in
          onPick(image)
          dismiss()
        }
        .id(term)
        .navigationTitle("7TV stickers")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
          ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
        }
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search 7TV")
        .onChange(of: query) { _, value in query = String(value.prefix(64)) }
      }
    }

    private struct Results: View {
      let query: String
      let pick: (Emote) -> Void
      @State private var stickers: [SevenTV.Sticker]
      @State private var page = 1
      @State private var retry = 0
      @State private var phase: Phase
      private enum Phase { case loading, failed, more, end }

      init(query: String, pick: @escaping (Emote) -> Void) {
        self.query = query
        self.pick = pick
        if let cached = SevenTV.shared.cachedSearch(query, page: 1) {
          _stickers = State(initialValue: cached.stickers)
          _phase = State(initialValue: 1 < cached.pageCount ? .more : .end)
        } else {
          _stickers = State(initialValue: [])
          _phase = State(initialValue: .loading)
        }
      }

      var body: some View {
        ScrollView {
          VStack(spacing: 16) {
            Text("Searches go to 7TV. Your photo or video stays in whisp.")
              .font(.footnote).foregroundStyle(.secondary)
            // Animated tiles tick only their own image, and only while on screen; the grid
            // and still tiles never re-evaluate on a frame tick.
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 74), spacing: 8)], spacing: 14) {
              ForEach(stickers) { sticker in
                Tile(sticker: sticker, pick: pick)
              }
            }
            switch phase {
            case .loading: ProgressView().accessibilityLabel("Finding stickers")
            case .failed:
              Text("Couldn’t reach 7TV. Your edits are still here.")
              Button("Try Again") { retry += 1 }
            case .more:
              Button("Show More") { page += 1 }
                .buttonStyle(.bordered)
            case .end:
              if stickers.isEmpty { ContentUnavailableView.search(text: query) }
            }
          }
          .padding()
        }
        .scrollDismissesKeyboard(.immediately)
        .task(id: [page, retry]) {
          let cached = SevenTV.shared.cachedSearch(query, page: page)
          if cached == nil { phase = .loading }
          do {
            if cached == nil && page == 1 && !query.isEmpty {
              try await Task.sleep(for: .milliseconds(180))
            }
            let result = try await SevenTV.shared.search(query, page: page)
            try Task.checkCancellation()
            let existing = Set(stickers.map(\.id))
            let added = result.stickers.filter { !existing.contains($0.id) }
            if !added.isEmpty { stickers += added }
            phase = page < result.pageCount ? .more : .end
            if !added.isEmpty {
              // Ends with this query and page: a new search, more results or closing the
              // picker cancels it. Tiles still on screen keep their own shared loads.
              await SevenTV.shared.prefetchPreviews(Array(added.prefix(SevenTV.previewCount)))
            }
          } catch {
            if !Task.isCancelled {
              Observability.record(error, during: "search emotes")
              phase = .failed
            }
          }
        }
      }
    }

    private struct Tile: View {
      let sticker: SevenTV.Sticker
      let pick: (Emote) -> Void
      @State private var image: Emote?
      @State private var failed = false
      @State private var retry = 0
      @State private var picking = false

      var body: some View {
        let shown = image ?? SevenTV.shared.cachedPreview(for: sticker)
        Button {
          if shown != nil {
            if let full = SevenTV.shared.cachedImage(for: sticker) {
              pick(full)
            } else if !picking {
              picking = true
            }
          } else {
            retry += 1
          }
        } label: {
          VStack(spacing: 4) {
            ZStack {
              if let shown {
                if shown.animated {
                  TimelineView(.animation(minimumInterval: 1 / 30)) { tick in
                    Image(uiImage: shown.frame(at: tick.date.timeIntervalSinceReferenceDate)).resizable().scaledToFit()
                  }
                } else {
                  Image(uiImage: shown.frame(at: 0)).resizable().scaledToFit()
                }
              } else if failed {
                Image(systemName: "arrow.clockwise")
              } else {
                RoundedRectangle(cornerRadius: 14).fill(.quaternary)
              }
            }
            .frame(width: 64, height: 64)
            Text(sticker.name).font(.caption).lineLimit(1)
          }
        }
        .buttonStyle(.plain)
        .overlay { if picking { ProgressView().allowsHitTesting(false) } }
        .disabled(picking || (shown == nil && !failed))
        .task(id: picking) {
          guard picking, let shown else { return }
          let chosen = (try? await SevenTV.shared.image(sticker)) ?? shown
          guard !Task.isCancelled else { return }
          picking = false
          pick(chosen)
        }
        .accessibilityLabel(failed ? "Retry \(sticker.name)" : sticker.name)
        .task(id: retry) {
          if let cached = SevenTV.shared.cachedPreview(for: sticker) {
            image = cached
            return
          }
          failed = false
          do {
            let result = try await SevenTV.shared.preview(sticker)
            try Task.checkCancellation()
            image = result
          } catch {
            if !Task.isCancelled { failed = true }
          }
        }
      }
    }
  }
#endif
