#if DEBUG
  import CoreGraphics
  import Foundation
  import ImageIO
  import SwiftUI
  import Synchronization
  import Testing
  import UIKit
  import WhispCore

  @testable import Whisp

  private final class NoopSubscription: Subscription, @unchecked Sendable {
    init() { super.init(noHandle: Subscription.NoHandle()) }
    required init(unsafeFromHandle handle: UInt64) { fatalError("test only") }
    override func cancel() {}
  }

  private final class BenchmarkCore: StubCore, @unchecked Sendable {
    let account = Account(id: "u-me", name: "Augie", imageUrl: nil, discordUsername: "augie")
    private let state = Mutex<(session: SessionState, listeners: [any SessionListener], doneCount: Int)>((.unknown, [], 0))

    override func sessionState() -> SessionState {
      state.withLock { $0.session }
    }

    override func subscribeSession(listener: any SessionListener) -> Subscription {
      let current = state.withLock { s -> SessionState in
        s.listeners.append(listener)
        return s.session
      }
      listener.onSessionChanged(state: current)
      return NoopSubscription()
    }

    override func subscribeOutbox(listener: any OutboxListener) -> Subscription { NoopSubscription() }
    override func subscribeInbox(listener: any InboxListener) -> Subscription { NoopSubscription() }
    override func subscribeFriends(listener: any FriendsListener) -> Subscription { NoopSubscription() }
    override func subscribeFriendRequests(listener: any FriendRequestsListener) -> Subscription { NoopSubscription() }
    override func subscribeGroups(listener: any GroupsListener) -> Subscription { NoopSubscription() }
    override func subscribeInboxCounts(listener: any InboxCountsListener) -> Subscription { NoopSubscription() }

    override func startLiveUpdates() async -> Subscription {
      try? await Task.sleep(for: .milliseconds(5))
      return NoopSubscription()
    }

    override func purgePlaintext() throws {
      Thread.sleep(forTimeInterval: 0.005)
    }

    override func restoreSession() async throws -> SessionState {
      try await Task.sleep(for: .milliseconds(5))
      let signedIn = SessionState.signedIn(account: account)
      let listeners = state.withLock { s -> [any SessionListener] in
        s.session = signedIn
        return s.listeners
      }
      for listener in listeners { listener.onSessionChanged(state: signedIn) }
      return signedIn
    }

    override func outbox() async throws -> [OutboxItem] {
      try await Task.sleep(for: .milliseconds(5))
      return []
    }

    override func prepareDevice() async throws -> DeviceInfo {
      try await Task.sleep(for: .milliseconds(40))
      return DeviceInfo(deviceId: "dev-1")
    }

    override func reshareSentKeys() async throws -> UInt32 {
      try await Task.sleep(for: .milliseconds(40))
      return 0
    }

    override func refreshInbox() async throws -> [InboxItem] {
      try await Task.sleep(for: .milliseconds(40))
      markDone()
      return []
    }

    override func friendRequests() async throws -> [FriendRequest] {
      try await Task.sleep(for: .milliseconds(40))
      markDone()
      return []
    }

    override func groups() async throws -> [GroupSummary] {
      try await Task.sleep(for: .milliseconds(40))
      markDone()
      return []
    }

    private func markDone() {
      state.withLock { $0.doneCount += 1 }
    }

    var completedRefreshes: Int {
      state.withLock { $0.doneCount }
    }
  }

  @Suite(.serialized) struct PerformanceBenchmarks {
    private static func ms(_ duration: Duration) -> Double {
      Double(duration.components.seconds) * 1000.0 + Double(duration.components.attoseconds) / 1e15
    }

    @Test @MainActor func benchmarkStartupAndLookups() async throws {
      // Orchestration only: BenchmarkCore answers after fixed sleeps. Real Rust,
      // Keychain and network costs are not measured here; whisp-core's
      // `BENCH_CORE|session_*` test counts secure store reads.
      let core = BenchmarkCore()
      let prefs = AppPreferences.ephemeral(onboarded: true)
      let model = AppModel(core: core, sends: NoopSends(), camera: CameraModel(source: .sample), directories: nil, preferences: prefs)
      model.beforeRestore = {
        try? await Task.sleep(for: .milliseconds(5))
        return nil
      }

      let clock = ContinuousClock()
      let start = clock.now
      await model.start()
      let startReturnedMs = Self.ms(clock.now - start)
      while core.completedRefreshes < 3 && clock.now - start < .seconds(5) {
        try await Task.sleep(for: .milliseconds(1))
      }
      try #require(core.completedRefreshes >= 3)
      let allFreshMs = Self.ms(clock.now - start)
      model.deactivate()
      print(String(format: "BENCH_IOS|startup_mock_core_signed_in_ms|%.2f", startReturnedMs))
      print(String(format: "BENCH_IOS|startup_mock_core_all_fresh_ms|%.2f", allFreshMs))

      // Lookup benchmark over 150 friends + 60 inbox + 20 groups
      let now = Date()
      let friends: [Friend] = (0..<150).map { i -> Friend in
        let unreadCount: UInt32 = i < 25 ? UInt32((i % 3) + 1) : 0
        let at = now.addingTimeInterval(-Double(i * 60))
        let activity = FriendActivity.received(mediaKind: .photo, at: at, unread: i < 25)
        return Friend(
          id: "u-\(i)", name: "Friend \(i)", imageUrl: nil, streak: UInt32(i % 15), streakExpiresAt: nil,
          unreadCount: unreadCount, activity: activity, encryptionReady: true)
      }
      let inbox: [InboxItem] = (0..<60).map { i -> InboxItem in
        let sender = i < 50 ? "u-\(i % 25)" : "stranger-\(i)"
        let kind: MediaKind = i % 2 == 0 ? .photo : .video
        return InboxItem(
          deliveryId: "del-\(i)", messageId: "msg-\(i)", senderId: sender,
          senderName: "Sender \(i)", receivedAt: now.addingTimeInterval(-Double(i * 30)),
          mediaKind: kind, groupId: nil)
      }
      let groups: [GroupSummary] = (0..<20).map { i -> GroupSummary in
        let unread: UInt32 = i < 5 ? 2 : 0
        return GroupSummary(
          id: "g-\(i)", name: "Group \(i)", memberCount: 5, memberAvatars: [],
          lastMessageAt: now.addingTimeInterval(-Double(i * 120)), lastSentByMe: false, unreadCount: unread)
      }
      model.seedForPreview(session: .signedIn(account: core.account), friends: .loaded(friends), inbox: inbox, groups: groups)

      var sink = 0
      let lookupStart = clock.now
      for _ in 0..<500 {
        sink += model.waitingPeople.count + model.waitingNames.count + model.person(for: "u-140").name.count
      }
      let lookupMs = Self.ms(clock.now - lookupStart)
      print(String(format: "BENCH_IOS|model_lookups_500_evals_ms|%.2f|sink=%d", lookupMs, sink))

      // FriendsScreen page-entry data prep across 50 body evaluations:
      // compare old uncached (2x FriendRows + O(F*I) rail scan) vs new cached AppModel.friendRows + railEntries.
      var oldPrepSink = 0
      var referenceRail: [RailEntry] = []
      let oldPrepStart = clock.now
      for _ in 0..<50 {
        let rows1 = FriendRows(friends: friends, inbox: inbox)
        let rows2 = FriendRows(friends: friends, inbox: inbox)
        var rail: [RailEntry] = rows2.rows.compactMap { row in
          let items = inbox.filter { $0.senderId == row.id && $0.groupId == nil }
          guard !items.isEmpty else { return nil }
          let newest = items.max { $0.receivedAt < $1.receivedAt }
          return RailEntry(
            id: row.id, name: row.friend.name, count: items.count, kind: newest?.mediaKind ?? FriendStatus(row.friend).mediaKind,
            at: newest?.receivedAt ?? .distantPast, target: .person(Person(row.friend)))
        }
        rail += groups.filter { $0.unreadCount > 0 }.map { group in
          RailEntry(
            id: group.id, name: group.name, count: Int(group.unreadCount), kind: .photo,
            at: group.lastMessageAt ?? .distantPast, target: .group(group.memberAvatars.map(model.person(for:))))
        }
        referenceRail = rail.sorted { $0.at > $1.at }
        oldPrepSink += rows1.rows.count + rail.count
      }
      let oldPrepMs = Self.ms(clock.now - oldPrepStart)

      var newPrepSink = 0
      let newPrepStart = clock.now
      for _ in 0..<50 {
        newPrepSink += model.friendRows.rows.count + model.railEntries.count
      }
      let newPrepMs = Self.ms(clock.now - newPrepStart)
      #expect(oldPrepSink == newPrepSink)
      #expect(referenceRail == model.railEntries)
      print(String(format: "BENCH_IOS|friends_screen_prep_50_evals_old_ms|%.2f|sink=%d", oldPrepMs, oldPrepSink))
      print(String(format: "BENCH_IOS|friends_screen_prep_50_evals_new_ms|%.2f|sink=%d", newPrepMs, newPrepSink))

      // Repeat-launch startup when legacy migration already completed (beforeRestore returns nil immediately)
      let repeatCore = BenchmarkCore()
      let repeatPrefs = AppPreferences.ephemeral(onboarded: true)
      repeatPrefs.legacyMigrationDone = true
      let repeatModel = AppModel(
        core: repeatCore, sends: NoopSends(), camera: CameraModel(source: .sample), directories: nil, preferences: repeatPrefs)
      repeatModel.beforeRestore = {
        if !repeatPrefs.legacyMigrationDone { try? await Task.sleep(for: .milliseconds(5)) }
        return nil
      }
      let repeatStart = clock.now
      await repeatModel.start()
      let repeatSignedInMs = Self.ms(clock.now - repeatStart)
      while repeatCore.completedRefreshes < 3 && clock.now - repeatStart < .seconds(5) {
        try await Task.sleep(for: .milliseconds(1))
      }
      let repeatFreshMs = Self.ms(clock.now - repeatStart)
      repeatModel.deactivate()
      print(String(format: "BENCH_IOS|startup_mock_core_repeat_signed_in_ms|%.2f", repeatSignedInMs))
      print(String(format: "BENCH_IOS|startup_mock_core_repeat_all_fresh_ms|%.2f", repeatFreshMs))
    }

    @Test @MainActor func benchmarkPageSwapAndProfileIcon() async throws {
      let clock = ContinuousClock()
      let person = Person(id: "u-me", name: "Augie", imageURL: nil)

      // 1) Profile tab icon rendering across 100 tab/badge updates (steady-state cached via ProfileIconCache)
      ProfileIconCache.shared.clear()
      _ = ProfileIconCache.shared.image(person: person, photo: nil, selected: false, colorScheme: .dark)
      _ = ProfileIconCache.shared.image(person: person, photo: nil, selected: true, colorScheme: .dark)
      var iconSink = 0
      let iconStart = clock.now
      for i in 0..<100 {
        let selected = (i % 3 == 2)
        let img = ProfileIconCache.shared.image(person: person, photo: nil, selected: selected, colorScheme: .dark)
        _ = img
        iconSink += 28
      }
      let iconMs = Self.ms(clock.now - iconStart)
      print(String(format: "BENCH_IOS|page_swap_profile_icon_100_renders_ms|%.2f|sink=%d", iconMs, iconSink))

      // 1b) AddIcon toolbar badge rendering across 100 FriendsScreen updates (cached via AddIconCache)
      AddIconCache.shared.clear()
      _ = AddIconCache.shared.image(count: 3, colorScheme: .dark, scale: 3)
      var addIconSink = 0
      let addIconStart = clock.now
      for _ in 0..<100 {
        _ = AddIconCache.shared.image(count: 3, colorScheme: .dark, scale: 3)
        addIconSink += 1
      }
      let addIconMs = Self.ms(clock.now - addIconStart)
      print(String(format: "BENCH_IOS|page_swap_add_icon_100_renders_ms|%.2f|sink=%d", addIconMs, addIconSink))

      // 2) TabSwipe interactive transition cycle (Camera -> Friends -> Camera)
      let model = PreviewEnvironment.signedIn.makeModel()
      let router = model.router
      let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
      let window = UIWindow(windowScene: scene)
      let host = UIHostingController(rootView: MainTabView().environment(model).environment(router))
      window.rootViewController = host
      window.isHidden = false
      defer { window.isHidden = true }
      let deadline = ContinuousClock.now + .seconds(5)
      while UITabBarController.all(under: host).first?.selectedIndex != 1 && ContinuousClock.now < deadline {
        try await Task.sleep(for: .milliseconds(10))
      }
      if let tabs = UITabBarController.all(under: host).first {
        let drag = PageDrag(width: max(390, tabs.view.bounds.width), left: false)
        let swapStart = clock.now
        let slide = TabSlide(drag: drag, destination: .friends)
        slide.begin(in: tabs, forward: false, router: router, source: .camera)
        for step in 1...10 {
          slide.track(.drag(CGFloat(step) / 10.0))
        }
        slide.track(.end(progress: 1.0, velocity: 900, commit: true))
        let swapMs = Self.ms(clock.now - swapStart)
        print(String(format: "BENCH_IOS|page_swap_tab_slide_begin_drag_end_ms|%.2f", swapMs))
      }
    }

    @Test @MainActor func benchmarkAnimationsAndDrawing() throws {
      let clock = ContinuousClock()

      // 1) ToolArc.path(in:) across 60 fold frames + 60 bend frames x 20 cycles = 2400 paths
      var pathSink: CGFloat = 0
      let arcStart = clock.now
      for _ in 0..<20 {
        for frame in 0..<60 {
          let p = CGFloat(frame) / 59.0
          let arc1 = ToolArc(flat: false, progress: p, bend: 1)
          let r1 = CGRect(x: 0, y: 0, width: arc1.width, height: arc1.height)
          pathSink += arc1.path(in: r1).boundingRect.width
          let arc2 = ToolArc(flat: false, progress: 1, bend: p)
          let r2 = CGRect(x: 0, y: 0, width: arc2.width, height: arc2.height)
          pathSink += arc2.path(in: r2).boundingRect.height
        }
      }
      let arcMs = Self.ms(clock.now - arcStart)
      print(String(format: "BENCH_IOS|anim_tool_arc_2400_paths_ms|%.2f|sink=%.1f", arcMs, pathSink))

      // 2) Markup drawing: 20 committed strokes rendered once + 150-point incremental active stroke
      let canvas = CGSize(width: 390, height: 844)
      var committed: [Markup] = []
      for s in 0..<20 {
        var stroke = Markup.Stroke(kind: .pen, ink: .white, weight: .medium, start: CGPoint(x: 0.1, y: 0.05 + CGFloat(s) * 0.04))
        for i in 1..<40 {
          stroke.extend(to: CGPoint(x: 0.1 + CGFloat(i) / 40.0 * 0.8, y: 0.05 + CGFloat(s) * 0.04 + CGFloat(i % 3) * 0.01))
        }
        committed.append(.stroke(stroke))
      }
      let format = UIGraphicsImageRendererFormat()
      format.scale = 1
      let renderer = UIGraphicsImageRenderer(size: canvas, format: format)
      // Active stroke per touch sample at device scale (3x), drawn into a reused full-screen
      // backing store like the Canvas: the former incremental bitmap (draw the new segment,
      // then copy the whole bitmap into an image and composite it) against stroking the
      // incrementally built vector path.
      let scale: CGFloat = 3
      let pxW = Int(canvas.width * scale), pxH = Int(canvas.height * scale)
      func backing() throws -> CGContext {
        let context = try #require(CGContext(
          data: nil, width: pxW, height: pxH, bitsPerComponent: 8, bytesPerRow: 0,
          space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        context.translateBy(x: 0, y: CGFloat(pxH))
        context.scaleBy(x: scale, y: -scale)
        return context
      }
      let samples = (1...150).map { i in
        CGPoint(x: (0.1 + CGFloat(i) / 150.0 * 0.8) * canvas.width, y: (0.5 + sin(CGFloat(i) * 0.15) * 0.2) * canvas.height)
      }
      let start = CGPoint(x: 0.1 * canvas.width, y: 0.5 * canvas.height)
      let screen = try backing()
      let rasterStart = clock.now
      let raster = try backing()
      raster.setStrokeColor(UIColor.white.cgColor)
      raster.setLineWidth(5)
      raster.setLineCap(.round)
      raster.setLineJoin(.round)
      var previous = start, mid = start
      var rasterSink = 0
      for point in samples {
        let next = CGPoint(x: (point.x + previous.x) / 2, y: (point.y + previous.y) / 2)
        raster.beginPath()
        raster.move(to: mid)
        raster.addQuadCurve(to: next, control: previous)
        raster.strokePath()
        previous = point
        mid = next
        let image = try #require(raster.makeImage())
        screen.clear(CGRect(origin: .zero, size: canvas))
        screen.draw(image, in: CGRect(origin: .zero, size: canvas))
        rasterSink += image.width
      }
      let rasterMs = Self.ms(clock.now - rasterStart)

      let editor = MarkupEditor()
      editor.history.commit(committed)
      editor.start(at: start, canvas: canvas)
      var markupSink = 0
      let vectorStart = clock.now
      for point in samples {
        editor.drag(to: point, canvas: canvas)
        let segments = try #require(editor.activeSegments(in: canvas))
        screen.clear(CGRect(origin: .zero, size: canvas))
        Markup.Stroke.strokeOpaque(segments.tail, in: screen, ink: .white, width: 5)
        markupSink += segments.tail.isEmpty ? 0 : 1
      }
      let vectorMs = Self.ms(clock.now - vectorStart)
      #expect(markupSink == 150 && rasterSink == 150 * pxW)
      // Committed layer rendered once; it never redraws while a stroke is active.
      _ = renderer.image { ctx in
        for item in committed { item.draw(in: ctx.cgContext, canvas: canvas) }
      }
      print(String(format: "BENCH_IOS|anim_markup_150_samples_3x_raster_copy_ms|%.2f", rasterMs))
      print(String(format: "BENCH_IOS|anim_markup_150_samples_3x_vector_ms|%.2f", vectorMs))

      // A long thick highlighter (1200 samples) per touch sample at 3x: the
      // former single growing path (copied and stroked whole every sample)
      // against sealed segments, each stroked once when it seals, plus the tail.
      let long = (1...1200).map { i in
        CGPoint(
          x: (0.5 + 0.4 * sin(CGFloat(i) * 0.011)) * canvas.width,
          y: (0.5 + 0.4 * cos(CGFloat(i) * 0.017)) * canvas.height)
      }
      func strokeBench(_ draw: (MarkupEditor) throws -> Void) rethrows -> (total: Double, worst: Double) {
        let editor = MarkupEditor()
        editor.tool = .brush(.highlighter)
        editor.weight = .thick
        editor.start(at: long[0], canvas: canvas)
        var total = 0.0, worst = 0.0
        for point in long.dropFirst() {
          let sampleStart = clock.now
          editor.drag(to: point, canvas: canvas)
          try draw(editor)
          let sampleMs = Self.ms(clock.now - sampleStart)
          total += sampleMs
          worst = max(worst, sampleMs)
        }
        return (total, worst)
      }
      let width = Markup.Stroke(kind: .highlighter, ink: .white, weight: .thick, start: .zero).width(in: canvas)
      let former = CGMutablePath()
      var formerPrevious = long[0], formerBuilt = 0
      former.move(to: formerPrevious)
      let growing = try strokeBench { editor in
        let points = try #require(editor.activeStroke).points
        for point in points.dropFirst(formerBuilt) {
          let p = CGPoint(x: point.x * canvas.width, y: point.y * canvas.height)
          former.addQuadCurve(
            to: CGPoint(x: (p.x + formerPrevious.x) / 2, y: (p.y + formerPrevious.y) / 2), control: formerPrevious)
          formerPrevious = p
        }
        formerBuilt = points.count
        let finished = try #require(former.mutableCopy())
        finished.addLine(to: formerPrevious)
        screen.clear(CGRect(origin: .zero, size: canvas))
        Markup.Stroke.strokeOpaque(finished, in: screen, ink: .yellow, width: width)
      }
      let sealedLayer = try backing()
      var drawnSealed = 0
      let segmented = try strokeBench { editor in
        let segments = try #require(editor.activeSegments(in: canvas))
        for path in segments.sealed.dropFirst(drawnSealed) {
          Markup.Stroke.strokeOpaque(path, in: sealedLayer, ink: .yellow, width: width)
        }
        drawnSealed = segments.sealed.count
        screen.clear(CGRect(origin: .zero, size: canvas))
        Markup.Stroke.strokeOpaque(segments.tail, in: screen, ink: .yellow, width: width)
      }
      #expect(drawnSealed == 1199 / ActiveSegments.samples)
      // What `ActiveMarkupLayer` now does: each sealed part into bounded tiles, plus the tail.
      var tileCount = 0
      let tiled = try strokeBench { editor in
        let segments = try #require(editor.activeSegments(in: canvas))
        _ = editor.sealedTiles.update(
          stroke: editor.activeSerial, sealed: segments.sealed, canvas: canvas, scale: 3, ink: .yellow, width: width)
        tileCount = editor.sealedTiles.tileCount
        screen.clear(CGRect(origin: .zero, size: canvas))
        Markup.Stroke.strokeOpaque(segments.tail, in: screen, ink: .yellow, width: width)
      }
      print(String(format: "BENCH_IOS|markup_1200_thick_highlighter_tiles_total_ms|%.2f|worst_sample_ms=%.2f|tiles=%d", tiled.total, tiled.worst, tileCount))
      print(String(format: "BENCH_IOS|markup_1200_thick_highlighter_growing_path_total_ms|%.2f|worst_sample_ms=%.2f", growing.total, growing.worst))
      print(String(format: "BENCH_IOS|markup_1200_thick_highlighter_segments_total_ms|%.2f|worst_sample_ms=%.2f", segmented.total, segmented.worst))

      // Eraser sweep over 20 strokes: geometry built per sample (former) vs once per sweep.
      let sweep = (0...120).map { i in CGPoint(x: CGFloat(i) / 120 * canvas.width, y: canvas.height * 0.3) }
      let rebuildStart = clock.now
      var rebuilt = committed
      for point in sweep {
        rebuilt.removeAll { $0.contains(point, in: canvas, tolerance: 10) }
      }
      let rebuildMs = Self.ms(clock.now - rebuildStart)
      let eraser = MarkupEditor()
      eraser.history.commit(committed)
      eraser.tool = .eraser
      let cachedStart = clock.now
      eraser.start(at: sweep[0], canvas: canvas)
      for point in sweep.dropFirst() { eraser.drag(to: point, canvas: canvas) }
      let cachedMs = Self.ms(clock.now - cachedStart)
      #expect(eraser.committedVisible == rebuilt)
      print(String(format: "BENCH_IOS|markup_erase_121_samples_rebuild_ms|%.2f|left=%d", rebuildMs, rebuilt.count))
      print(String(format: "BENCH_IOS|markup_erase_121_samples_cached_ms|%.2f|left=%d", cachedMs, eraser.committedVisible.count))

      // 2b) BurnFront 60-frame x 5-layer burn dissolve (390x844) + numerical parity vs direct BurnNoise
      let burnRect = CGRect(x: 0, y: 0, width: 390, height: 844)
      let reaches: [CGFloat] = [0, 26, 10, 6, 3.5]
      // Parity check at progress = 0.42
      let refBase = burnRect.maxY + BurnFront.height - 0.42 * (burnRect.height + 2 * BurnFront.height)
      let refRow = Double(refBase)
      var refPath = Path()
      refPath.move(to: CGPoint(x: burnRect.minX, y: burnRect.minY))
      var rx = burnRect.minX
      while rx <= burnRect.maxX + 2 {
        let px = Double(rx)
        let rise =
          BurnNoise.noise(px / 70, refRow / 70) * 40 + BurnNoise.noise(px / 18 + 31, refRow / 18) * 14
          + BurnNoise.noise(px / 6 + 7, refRow / 6) * 4
        refPath.addLine(to: CGPoint(x: rx, y: refBase - rise))
        rx += 2
      }
      refPath.addLine(to: CGPoint(x: burnRect.maxX + 2, y: burnRect.minY))
      refPath.closeSubpath()
      let optPath = BurnFront(progress: 0.42, reach: 0).path(in: burnRect)
      // SwiftUI Path stores 32-bit Float internally while CGPath stores 64-bit Double (~1.5e-5 pt at y=500).
      #expect(abs(optPath.boundingRect.minY - refPath.boundingRect.minY) < 1e-4)
      #expect(abs(optPath.boundingRect.maxY - refPath.boundingRect.maxY) < 1e-4)

      var burnOldSink: CGFloat = 0
      let burnOldStart = clock.now
      for frame in 0..<60 {
        let p = Double(frame) / 59.0
        for reach in reaches {
          let base = burnRect.maxY + BurnFront.height - p * (burnRect.height + 2 * BurnFront.height)
          let row = Double(base)
          var path = Path()
          path.move(to: CGPoint(x: burnRect.minX, y: burnRect.minY))
          var x = burnRect.minX
          while x <= burnRect.maxX + 2 {
            let px = Double(x)
            let rise =
              BurnNoise.noise(px / 70, row / 70) * 40 + BurnNoise.noise(px / 18 + 31, row / 18) * 14
              + BurnNoise.noise(px / 6 + 7, row / 6) * 4
            path.addLine(to: CGPoint(x: x, y: base - rise + reach))
            x += 2
          }
          path.addLine(to: CGPoint(x: burnRect.maxX + 2, y: burnRect.minY))
          path.closeSubpath()
          burnOldSink += path.boundingRect.height
        }
      }
      let burnOldMs = Self.ms(clock.now - burnOldStart)

      var burnNewSink: CGFloat = 0
      let burnNewStart = clock.now
      for frame in 0..<60 {
        let p = Double(frame) / 59.0
        for reach in reaches {
          burnNewSink += BurnFront(progress: p, reach: reach).path(in: burnRect).boundingRect.height
        }
      }
      let burnNewMs = Self.ms(clock.now - burnNewStart)
      #expect(abs(burnOldSink - burnNewSink) < 1e-3)
      print(String(format: "BENCH_IOS|anim_burn_60f_5layers_old_ms|%.2f|sink=%.1f", burnOldMs, burnOldSink))
      print(String(format: "BENCH_IOS|anim_burn_60f_5layers_new_ms|%.2f|sink=%.1f", burnNewMs, burnNewSink))

      // 3) StampLayer at 30Hz for 150 frames: static text run draws once, only animated emote ticks at 30Hz
      let webpData = try syntheticAnimatedWebP(width: 64, height: 64, frames: 64)
      let emote = try Emote.decode(webpData)
      let stamps: [Stamp] = [
        Stamp(content: .text("hello world whisp", .bold, .white), center: CGPoint(x: 0.5, y: 0.3)),
        Stamp(content: .text("another floating line", .italic, .yellow), center: CGPoint(x: 0.5, y: 0.5)),
        Stamp(content: .text("monospaced tag 123", .mono, .blue), center: CGPoint(x: 0.5, y: 0.7)),
        Stamp(content: .emote(emote), center: CGPoint(x: 0.3, y: 0.4)),
      ]
      let runs = StampRun.split(stamps)
      let stampStart = clock.now
      for run in runs where !run.animated {
        _ = renderer.image { _ in
          for stamp in run.stamps { stamp.draw(in: canvas, at: 0) }
        }
      }
      let animatedRuns = runs.filter(\.animated)
      let emoteRenderer = UIGraphicsImageRenderer(size: CGSize(width: 120, height: 120), format: format)
      for frame in 0..<150 {
        let t = Double(frame) / 30.0
        _ = emoteRenderer.image { _ in
          for run in animatedRuns {
            for stamp in run.stamps { stamp.draw(in: CGSize(width: 120, height: 120), at: t) }
          }
        }
      }
      let stampMs = Self.ms(clock.now - stampStart)
      print(String(format: "BENCH_IOS|anim_stamps_150_frames_ms|%.2f", stampMs))

      // 4) Emote.frame(at:) x 50,000 ticks on 64-frame emote
      var frameSink = 0
      let frameStart = clock.now
      for i in 0..<50_000 {
        frameSink += Int(emote.frame(at: Double(i) * 0.033).size.width)
      }
      let frameMs = Self.ms(clock.now - frameStart)
      print(String(format: "BENCH_IOS|anim_emote_50k_frame_lookups_ms|%.2f|sink=%d", frameMs, frameSink))

      // 5) Emote.decode x 10 on 64-frame WebP
      let decodeStart = clock.now
      for _ in 0..<10 {
        _ = try Emote.decode(webpData)
      }
      let decodeMs = Self.ms(clock.now - decodeStart)
      print(String(format: "BENCH_IOS|emote_decode_10x_webp_ms|%.2f", decodeMs))
    }

    /// A 12 MP capture with a caption, as queued for a send: the former path (full-size
    /// render and 0.95 JPEG, then the compressor's decode, downsample and 0.82 JPEG) against
    /// the send export (decode at the send size, one 0.82 JPEG, compressor copy).
    @Test func benchmarkPhotoSendExport() async throws {
      let clock = ContinuousClock()
      let source = try TestImages.jpeg(width: 4032, height: 3024, orientation: 6)
      defer { CaptureStore.remove(source) }
      let review = try #require(await CaptureStore.decodeForDisplay(source))
      let capture = Capture(fileURL: source, media: .photo(review))
      let captions = [Caption(text: "benchmark caption", y: 0.2)]
      let canvas = CGSize(width: 393, height: 852)
      var former: [Double] = []
      var single: [Double] = []
      for _ in 0..<3 {
        let compressed = try CaptureStore.newFile(extension: "jpeg")
        defer { CaptureStore.remove(compressed) }
        let start = clock.now
        let library = try await CaptionRenderer.render(capture, captions: captions, canvas: canvas, for: .library)
        try await MediaCompressor.compress(.photo, from: library.fileURL.path, to: compressed.path)
        former.append(Self.ms(clock.now - start))
        CaptureStore.remove(library.fileURL)

        let queued = try CaptureStore.newFile(extension: "jpeg")
        defer { CaptureStore.remove(queued) }
        let sendStart = clock.now
        let sent = try await CaptionRenderer.render(capture, captions: captions, canvas: canvas, for: .send)
        try await MediaCompressor.compress(.photo, from: sent.fileURL.path, to: queued.path)
        single.append(Self.ms(clock.now - sendStart))
        CaptureStore.remove(sent.fileURL)
      }
      print(String(format: "BENCH_IOS|photo_send_12mp_two_pass_ms|%.2f", former.sorted()[1]))
      print(String(format: "BENCH_IOS|photo_send_12mp_single_pass_ms|%.2f", single.sorted()[1]))
    }

    @Test(.enabled(if: ProcessInfo.processInfo.environment["WHISP_BENCH_LIVE"] == "1"))
    func benchmarkSevenTVLiveNetworkAndCache() async throws {
      let clock = ContinuousClock()
      let dir = URL.temporaryDirectory.appending(path: "whisp-bench-7tv-\(UUID().uuidString)", directoryHint: .isDirectory)
      defer { try? FileManager.default.removeItem(at: dir) }
      let client = SevenTV(diskDirectory: dir)

      // 1) COLD cache: search + 16 picker previews
      let coldSearchStart = clock.now
      let page = try await client.search("", page: 1)
      let coldSearchMs = Self.ms(clock.now - coldSearchStart)
      let sample = Array(page.emotes.prefix(16))

      let coldPreviewStart = clock.now
      let previewOk = await withTaskGroup(of: Bool.self) { group in
        for emote in sample {
          group.addTask { (try? await client.preview(emote)) != nil }
        }
        var ok = 0
        for await success in group where success { ok += 1 }
        return ok
      }
      let coldPreviewMs = Self.ms(clock.now - coldPreviewStart)

      // Allow background disk writes to complete before simulating fresh-launch warm disk reload.
      try await Task.sleep(for: .milliseconds(250))

      // 2) WARM DISK cache (fresh app launch: memory cleared, device disk cache populated)
      client.clearMemoryCache()
      let warmDiskStart = clock.now
      let diskPage = try await client.search("", page: 1)
      let diskOk = await withTaskGroup(of: Bool.self) { group in
        for emote in diskPage.emotes.prefix(16) {
          group.addTask { (try? await client.preview(emote)) != nil }
        }
        var ok = 0
        for await success in group where success { ok += 1 }
        return ok
      }
      let warmDiskMs = Self.ms(clock.now - warmDiskStart)

      // 3) WARM MEMORY cache (re-open picker / scroll back)
      let warmMemStart = clock.now
      let memPage = try await client.search("", page: 1)
      let memOk = await withTaskGroup(of: Bool.self) { group in
        for emote in memPage.emotes.prefix(16) {
          group.addTask { (try? await client.preview(emote)) != nil }
        }
        var ok = 0
        for await success in group where success { ok += 1 }
        return ok
      }
      let warmMemMs = Self.ms(clock.now - warmMemStart)

      // 4) COLD full-res image() (3x/4x WebP) for apples-to-apples full-res comparison
      client.clearAllCaches()
      let coldFullStart = clock.now
      let fullOk = await withTaskGroup(of: Bool.self) { group in
        for emote in sample {
          group.addTask { (try? await client.image(emote)) != nil }
        }
        var ok = 0
        for await success in group where success { ok += 1 }
        return ok
      }
      let coldFullMs = Self.ms(clock.now - coldFullStart)
      #expect(previewOk == 16)
      #expect(diskOk == 16)
      #expect(memOk == 16)
      #expect(fullOk == 16)

      print(String(format: "BENCH_IOS|seventv_cold_search_ms|%.2f|count=%d", coldSearchMs, page.emotes.count))
      print(String(format: "BENCH_IOS|seventv_cold_16_previews_ms|%.2f|ok=%d/16", coldPreviewMs, previewOk))
      print(String(format: "BENCH_IOS|seventv_cold_16_full_images_ms|%.2f|ok=%d/16", coldFullMs, fullOk))
      print(String(format: "BENCH_IOS|seventv_cold_picker_total_ms|%.2f", coldSearchMs + coldPreviewMs))
      print(String(format: "BENCH_IOS|seventv_warm_disk_relaunch_ms|%.2f|ok=%d/16", warmDiskMs, diskOk))
      print(String(format: "BENCH_IOS|seventv_warm_memory_reopen_ms|%.2f|ok=%d/16", warmMemMs, memOk))
    }

    private func syntheticAnimatedWebP(width: Int, height: Int, frames: Int) throws -> Data {
      let base64 = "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"
      guard let data = Data(base64Encoded: base64) else { throw URLError(.cannotDecodeContentData) }
      return data
    }
  }

  private final class HistoryBenchmarkCore: StubCore, @unchecked Sendable {
    let page: FriendHistoryPage

    override init() {
      let now = Date()
      let entries = (0..<1000).map { index in
        FriendHistoryEntry(id: String(index), sentByMe: index.isMultiple(of: 2),
          sentAt: now.addingTimeInterval(-60 * Double(index)), openedAt: index == 0 ? nil : now, mediaKind: .video)
      }
      page = FriendHistoryPage(sent: 500, received: 500, entries: entries, nextCursor: nil)
      super.init()
    }

    override func cachedFriendHistory(friendId: String) -> FriendHistoryPage? { page }
  }

  @MainActor private final class HistoryDrag: NSObject {
    let navigation: HistoryNavigation
    var frames: [Double] = []
    var last = CACurrentMediaTime()

    init(navigation: HistoryNavigation) {
      self.navigation = navigation
    }

    @objc func tick(_ link: CADisplayLink) {
      let now = CACurrentMediaTime()
      frames.append((now - last) * 1000)
      last = now
      navigation.track(CGFloat(frames.count) / 30)
      if frames.count == 30 { link.invalidate() }
    }
  }

  extension PerformanceBenchmarks {
    /// Stress a fully expanded timeline. No network or private user data.
    @Test @MainActor func benchmarkHistorySwipe() async throws {
      let model = makeModel(HistoryBenchmarkCore())
      let navigation = model.router.history
      let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
      let window = UIWindow(windowScene: scene)
      let root = Color.clear.modifier(HistoryPages(navigation: navigation)).environment(model).environment(model.router)
      let host = UIHostingController(rootView: root)
      window.rootViewController = host
      window.isHidden = false
      defer { window.isHidden = true }
      host.view.layoutIfNeeded()
      let friend = Friend(id: "sample", name: "Sample", imageUrl: nil, streak: 0)
      let drag = HistoryDrag(navigation: navigation)
      try #require(navigation.begin(friend))
      let link = CADisplayLink(target: drag, selector: #selector(HistoryDrag.tick(_:)))
      defer { link.invalidate() }
      link.add(to: .main, forMode: .common)
      try await waitUntil { drag.frames.count >= 30 }
      let frames = drag.frames.sorted()
      try #require(frames.count == 30)
      print(String(format: "BENCH_IOS|history_swipe_1000|median_ms=%.2f|p95_ms=%.2f|max_ms=%.2f", frames[15], frames[28], frames[29]))
      navigation.settle(open: true, animated: false)
      #expect(navigation.isOpen)
    }
  }

  private struct NoopSends: SendScheduling {
    func runNow(jobIds: [String]?) {}
  }
#endif
