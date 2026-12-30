import Foundation
import ImageIO
import Synchronization
import Testing
import UIKit
import UniformTypeIdentifiers
import WhispCore

@testable import Whisp

@Suite struct SendRunnerTests {
  @Test func runsAPreviewJobFromCompressionToSent() async throws {
    let core = PreviewCore(latency: .zero)
    let source = try TestImages.jpeg(width: 1600, height: 1200, orientation: 1)
    let jobId = try await core.enqueueSend(
      request: SendRequest(sourcePath: source.path(percentEncoded: false), mediaKind: .photo, recipientIds: ["u-maya"]))
    let runner = SendRunner(
      core: core,
      compress: { kind, source, output in try await MediaCompressor.compress(kind, from: source, to: output) },
      startTransfer: { _ in Issue.record("no transfer expected") })

    let outcome = await runner.run()

    #expect(outcome == SendRunOutcome(isComplete: true, wantsForegroundRetry: false))
    #expect(try await core.outbox().first { $0.jobId == jobId }?.status == .sent)
  }

  @Test func stopsWithoutRetryingWhenTheCoreIsNotImplemented() async {
    let core = ScriptedCore(steps: [])
    let runner = SendRunner(core: core, compress: { _, _, _ in }, startTransfer: { _ in })
    let outcome = await runner.run(jobIds: ["job"])
    #expect(outcome.isComplete)
    #expect(!outcome.wantsForegroundRetry)
    #expect(core.interruptions.isEmpty)
  }

  @Test func handsUploadsToTheTransferQueueAndWaits() async {
    let transfer = UploadTransfer(
      tag: "t", jobId: "job", method: "PUT", url: "https://upload.example/x", headers: [], bodyPath: "/tmp/body")
    let core = ScriptedCore(steps: [.success(.continue), .success(.upload(transfer: transfer))])
    let started = Mutex<[String]>([])
    let runner = SendRunner(core: core, compress: { _, _, _ in }, startTransfer: { t in started.withLock { $0.append(t.tag) } })

    let outcome = await runner.run(jobIds: ["job"])

    #expect(started.withLock { $0 } == ["t"])
    #expect(!outcome.isComplete, "the BGProcessing safety net stays scheduled")
    #expect(!outcome.wantsForegroundRetry)
  }

  @Test func reportsCompressionFailureAndFollowsTheReturnedStep() async {
    let core = ScriptedCore(
      steps: [.success(.compress(mediaKind: .photo, sourcePath: "/a", outputPath: "/b"))],
      interruptionStep: .blocked(reason: "compression"))
    let runner = SendRunner(
      core: core, compress: { _, _, _ in throw MediaCompressor.Failure.encodingFailed }, startTransfer: { _ in })

    let outcome = await runner.run(jobIds: ["job"])

    #expect(core.interruptions == [.compression])
    #expect(outcome.isComplete)
  }

  @Test func pendingConfirmationBacksOffThreeTimesThenRetriesLater() async {
    let core = ScriptedCore(steps: Array(repeating: .success(.awaitDeliveryConfirmation), count: 4))
    let sleeps = Mutex<[Duration]>([])
    let runner = SendRunner(
      core: core, compress: { _, _, _ in }, startTransfer: { _ in }, sleep: { d in sleeps.withLock { $0.append(d) } })

    let outcome = await runner.run(jobIds: ["job"])

    #expect(sleeps.withLock { $0 } == [.milliseconds(250), .milliseconds(500), .milliseconds(1000)])
    #expect(outcome == SendRunOutcome(isComplete: false, wantsForegroundRetry: true))
  }

  @Test func lockedKeychainReschedulesWithoutParkingTheJob() async {
    let core = ScriptedCore(steps: [.failure(.ProtectedDataUnavailable)])
    let runner = SendRunner(core: core, compress: { _, _, _ in }, startTransfer: { _ in })
    let outcome = await runner.run(jobIds: ["job"])
    #expect(outcome.wantsForegroundRetry)
    #expect(core.interruptions.isEmpty)
  }

  @Test func unexpectedErrorsParkTheJobWithAStorageInterruption() async {
    let core = ScriptedCore(steps: [.failure(.Storage(operation: "write", reason: "disk full"))])
    let runner = SendRunner(core: core, compress: { _, _, _ in }, startTransfer: { _ in })
    let outcome = await runner.run(jobIds: ["job"])
    #expect(core.interruptions == [.storage])
    #expect(outcome.isComplete)
  }

  @Test func oneShotFiresOnce() {
    let calls = Mutex<[Bool]>([])
    let once = OneShot { success in calls.withLock { $0.append(success) } }
    once.fire(false)
    once.fire(true)
    #expect(calls.withLock { $0 } == [false])
  }
}

@Suite struct TransferQueueTests {
  static let device = "0b6f3c1e-8f7a-4d3b-9a51-2c9d7e4f1a20"
  static let job = "5d2e9b47-13c8-4f6a-8e0d-7a1b3c5d9e2f"
  static let coreTag = "\(device).\(job)"
  static let expoTag = "\(device):\(job)"

  @Test func expoTaskDescriptionsMapToTheCoreTag() {
    #expect(TransferQueue.coreTag(forTaskDescription: Self.expoTag) == Self.coreTag)
    #expect(TransferQueue.coreTag(forTaskDescription: Self.coreTag) == Self.coreTag)
    // Anything else is passed on unchanged for the core to reject.
    #expect(TransferQueue.coreTag(forTaskDescription: "a:b:c") == "a:b:c")
  }

  @Test func anExpoUploadStillRunningIsNotStartedAgain() {
    #expect(TransferQueue.isRunning(Self.coreTag, among: [nil, Self.expoTag]))
    #expect(TransferQueue.isRunning(Self.coreTag, among: [Self.coreTag]))
    #expect(!TransferQueue.isRunning(Self.coreTag, among: [nil, "\(Self.device):other"]))
  }

  @Test func anExpoUploadFinishingAfterTheUpdateIsRecordedUnderTheCoreTag() throws {
    let core = TransferRecordingCore()
    let url = try #require(URL(string: "https://upload.example/x"))
    let response = HTTPURLResponse(url: url, statusCode: 201, httpVersion: nil, headerFields: nil)

    TransferQueue.recordCompletion(taskDescription: Self.expoTag, response: response, error: nil, core: core)
    TransferQueue.recordCompletion(taskDescription: Self.coreTag, response: nil, error: URLError(.timedOut), core: core)

    #expect(core.recorded == [.init(tag: Self.coreTag, outcome: .completed(httpStatus: 201)), .init(tag: Self.coreTag, outcome: .transportError)])
  }

  @Test func tasksWithoutADescriptionAreIgnored() {
    let core = TransferRecordingCore()
    TransferQueue.recordCompletion(taskDescription: nil, response: nil, error: nil, core: core)
    #expect(core.recorded.isEmpty)
  }
}

/// Records `recordTransferResult` calls.
private final class TransferRecordingCore: StubCore, @unchecked Sendable {
  struct Call: Equatable {
    var tag: String
    var outcome: TransferOutcome
  }

  private let calls = Mutex<[Call]>([])
  var recorded: [Call] { calls.withLock { $0 } }

  override func recordTransferResult(transferTag: String, outcome: TransferOutcome) throws {
    calls.withLock { $0.append(Call(tag: transferTag, outcome: outcome)) }
  }
}

@Suite struct MediaCompressorTests {
  @Test func appliesOrientationDownscalesAndStripsMetadata() async throws {
    // 3000x2000 pixels tagged "rotate 90° CW": displays as 2000x3000.
    let source = try TestImages.jpeg(width: 3000, height: 2000, orientation: 6, withGPS: true)
    let output = URL.temporaryDirectory.appending(path: "\(UUID().uuidString).jpg")

    try await MediaCompressor.compress(.photo, from: source.path(percentEncoded: false), to: output.path(percentEncoded: false))

    let image = try #require(CGImageSourceCreateWithURL(output as CFURL, nil))
    let properties = try #require(CGImageSourceCopyPropertiesAtIndex(image, 0, nil) as? [CFString: Any])
    #expect(properties[kCGImagePropertyPixelWidth] as? Int == 853)
    #expect(properties[kCGImagePropertyPixelHeight] as? Int == 1280)
    #expect(properties[kCGImagePropertyGPSDictionary] == nil)
    #expect((properties[kCGImagePropertyOrientation] as? Int ?? 1) == 1)
    #expect(!FileManager.default.fileExists(atPath: output.path(percentEncoded: false) + ".partial"))
  }

  @Test func failsWithoutLeavingPartialFiles() async {
    let output = URL.temporaryDirectory.appending(path: "\(UUID().uuidString).jpg").path(percentEncoded: false)
    await #expect(throws: MediaCompressor.Failure.unreadableSource) {
      try await MediaCompressor.compress(.photo, from: "/nonexistent.jpg", to: output)
    }
    #expect(!FileManager.default.fileExists(atPath: output + ".partial"))
    #expect(!FileManager.default.fileExists(atPath: output))
  }
}

@Suite struct CaptureStoreTests {
  @Test func photoReviewBoundsDecodedPixelsAndKeepsTheOrientedOriginal() async throws {
    let url = try TestImages.jpeg(width: 4032, height: 3024, orientation: 6)
    defer { CaptureStore.remove(url) }
    let image = try #require(await CaptureStore.decodeForDisplay(url))
    #expect(image.size == CGSize(width: 1536, height: 2048))
    #expect(image.imageOrientation == .up)
    let original = try #require(UIImage(contentsOfFile: url.path(percentEncoded: false)))
    #expect(original.size == CGSize(width: 3024, height: 4032))
  }

  /// The camera returns HEIC on most devices; the file name must say so.
  @Test func namesCapturesAfterTheirEncodedFormat() throws {
    let jpeg = try Data(contentsOf: TestImages.jpeg(width: 8, height: 8, orientation: 1))
    let heic = try TestImages.encoded(.heic)
    #expect(CaptureStore.fileExtension(for: jpeg) == "jpeg")
    #expect(CaptureStore.fileExtension(for: heic) == "heic")
    #expect(CaptureStore.fileExtension(for: Data("not an image".utf8)) == nil)
  }
}

@MainActor
func makeModel(_ core: any WhispCoreProtocol, camera: CameraModel = CameraModel(source: .sample)) -> AppModel {
  AppModel(
    core: core, sends: InProcessSends(core: core), camera: camera, directories: nil,
    preferences: .ephemeral(onboarded: true))
}

@MainActor
func waitUntil(timeout: Duration = .seconds(5), _ condition: () -> Bool) async throws {
  let deadline = ContinuousClock.now + timeout
  while !condition() {
    guard ContinuousClock.now < deadline else {
      Issue.record("condition not met within \(timeout)")
      return
    }
    try await Task.sleep(for: .milliseconds(20))
  }
}

@Suite @MainActor struct AutoSaveTests {
  @Test func asksOnceAndKeepsEachAccountsChoiceAcrossLaunches() {
    let preferences = AppPreferences.ephemeral(onboarded: true)
    func signedIn(_ account: Account) -> AppModel {
      let core = PreviewCore(latency: .zero)
      let model = AppModel(
        core: core, sends: InProcessSends(core: core), camera: CameraModel(source: .sample),
        directories: nil, preferences: preferences)
      model.seedForPreview(session: .signedIn(account: account))
      return model
    }
    let first = signedIn(PreviewData.account)
    #expect(!first.autoSaveSent)
    #expect(first.consumeAutoSavePrompt())
    let reopened = signedIn(PreviewData.account)
    #expect(!reopened.consumeAutoSavePrompt())
    #expect(!reopened.autoSaveSent)
    reopened.autoSaveSent = true
    #expect(signedIn(PreviewData.account).autoSaveSent)
    let other = Account(id: "other", name: "Sam", imageUrl: nil, discordUsername: "sam")
    let second = signedIn(other)
    #expect(!second.autoSaveSent)
    second.autoSaveSent = true
    second.autoSaveSent = false
    #expect(!second.consumeAutoSavePrompt())
  }

  @Test func copiesOnlyOncePerSendAndBeforeDiscardingTheSource() async throws {
    let core = PreviewCore(latency: .zero)
    let model = makeModel(core)
    await model.start()
    try await waitUntil { model.account != nil }
    await model.camera.start()
    var copies: [UUID] = []
    let cases = [(false, false), (true, true), (true, false)]
    for (index, (enabled, saved)) in cases.enumerated() {
      model.autoSaveSent = enabled
      try await model.camera.shoot()
      let capture = try #require(model.camera.capture)
      let sent = try await model.send(capture, to: .friends(["u-maya", "u-noah"]), alreadySaved: saved) { item in
        #expect(FileManager.default.fileExists(atPath: item.fileURL.path))
        let queued = try await core.outbox()
        #expect(queued.count == index + 1)
        #expect(queued.first?.recipientIds.count == 2)
        copies.append(item.id)
      }
      #expect(sent)
      #expect(copies == (enabled && !saved ? [capture.id] : []))
      #expect(!FileManager.default.fileExists(atPath: capture.fileURL.path))
    }
  }

  @Test func savesTheEditedVideoBeforeCleanup() async throws {
    let model = makeModel(PreviewCore(latency: .zero))
    await model.start()
    try await waitUntil { model.account != nil }
    await model.camera.start()
    model.autoSaveSent = true
    try await model.camera.startRecording()
    await model.camera.stopRecording()
    let original = try #require(model.camera.capture)
    let edits = CaptureEdits(canvas: CGSize(width: 300, height: 300), captions: [], markup: [])
    let export = try await edits.render(original, for: .send)
    defer { CaptureStore.remove(export.fileURL) }
    #expect(original.fileURL != export.fileURL)
    var saved: [URL] = []
    let sent = try await model.send(export, to: .group("g-climb")) { item in
      #expect(item.kind == .video)
      #expect(FileManager.default.fileExists(atPath: item.fileURL.path))
      saved.append(item.fileURL)
    }
    #expect(sent)
    #expect(saved == [export.fileURL])
  }

  @Test func settingsLinkPreservesTheReplyAndResetsTheProfileStack() throws {
    let router = Router()
    router.profilePath = [.devices]
    router.tab = .friends
    let friend = try #require(PreviewData.friends().first)
    router.history.open(friend, animated: false)
    router.composeFromHistory()
    router.showAutoSaveSetting()
    #expect(router.selectedTab == .profile)
    #expect(router.profilePath.isEmpty)
    #expect(router.highlightAutoSave)
    router.selectedTab = .camera
    #expect(router.isComposingFromHistory)
    #expect(router.target == .friends([friend.id]))
    router.reset()
    #expect(!router.highlightAutoSave)
  }

  @Test func photoLibraryFailureDoesNotTurnAQueuedGroupSendIntoARetry() async throws {
    let core = PreviewCore(latency: .zero)
    let model = makeModel(core)
    await model.start()
    try await waitUntil { model.account != nil }
    await model.camera.start()
    model.autoSaveSent = true
    try await model.camera.shoot()
    let capture = try #require(model.camera.capture)
    let sent = try await model.send(capture, to: .group("g-climb")) { _ in throw PhotoLibrary.Failure.denied }
    #expect(sent)
    #expect(model.camera.capture == nil)
    #expect(try await core.outbox().count == 1)
    #expect(model.sendNotice?.tone == .warning)
  }
}

@Suite @MainActor struct AppFlowTests {
  @Test func startRestoresSessionAndLoadsEveryChannel() async throws {
    let core = PreviewCore(latency: .zero)
    let model = makeModel(core)

    await model.start()
    try await waitUntil { model.friends.value != nil && !model.inbox.isEmpty && !model.groups.isEmpty }

    #expect(model.account == PreviewData.account)
    #expect(model.friends.value?.count == PreviewData.friends().count)
    #expect(model.requests.count == PreviewData.requests.count)
    #expect(model.unreadCount == 3 + 2, "direct inbox plus group unread")
    #expect(model.counts.friendRequests == 2)
  }

  @Test func notImplementedFriendsBecomeAFailedLoadable() async throws {
    let core = PreviewCore(behavior: .notImplemented, latency: .zero)
    let model = makeModel(core)

    await model.start()
    try await waitUntil { model.friends.problem != nil }

    #expect(model.friends.problem?.kind == .unavailable)
  }

  @Test func viewerAcknowledgesOnlyAfterDisplayAndDeletesPlaintextOnClose() async throws {
    let core = PreviewCore(latency: .zero)
    let item = PreviewData.inbox()[0]
    let maya = Person(id: "u-maya", name: "Maya", imageURL: nil)
    let viewer = ViewerModel(request: ViewerRequest(ViewerEntry(item: item, sender: maya)), core: core)

    await viewer.open()
    guard case .showing = viewer.phase else {
      Issue.record("expected the photo to be showing")
      return
    }
    #expect(try await core.refreshInbox().contains { $0.deliveryId == item.deliveryId }, "opening must not mark read")

    await viewer.didDisplay(item.deliveryId)
    #expect(try await !core.refreshInbox().contains { $0.deliveryId == item.deliveryId })

    let opened = try await core.openWhisp(deliveryId: PreviewData.inbox()[1].deliveryId)
    let second = ViewerModel(request: ViewerRequest(ViewerEntry(item: PreviewData.inbox()[1], sender: maya)), core: core)
    await second.open()
    await second.close()
    #expect(!FileManager.default.fileExists(atPath: opened.plaintextPath))
  }

  @Test func sendQueuesTheCaptureAndClearsIt() async throws {
    let core = PreviewCore(latency: .zero)
    let model = makeModel(core)
    await model.start()
    await model.camera.start()
    try await model.camera.shoot()
    let capture = try #require(model.camera.capture)

    #expect(try await model.send(capture, to: .friends(["u-maya"])))

    #expect(model.camera.capture == nil)
    #expect(!FileManager.default.fileExists(atPath: capture.fileURL.path(percentEncoded: false)))
    try await waitUntil { model.outbox.first?.status == .sent }
  }

  @Test func signOutDropsTheCaptureAndResetsNavigation() async throws {
    let core = PreviewCore(latency: .zero)
    let model = makeModel(core)
    await model.start()
    try await waitUntil { model.account != nil }
    await model.camera.start()
    try await model.camera.shoot()
    let capture = try #require(model.camera.capture)
    model.router.tab = .profile
    model.router.profilePath = [.devices]
    model.router.target = .group("g-climb")

    try await model.signOut()
    try await waitUntil { model.session == .signedOut }

    #expect(model.camera.capture == nil)
    #expect(!FileManager.default.fileExists(atPath: capture.fileURL.path(percentEncoded: false)))
    #expect(model.router.tab == .camera)
    #expect(model.router.profilePath.isEmpty)
    #expect(model.router.target == nil)
    #expect(model.groups.isEmpty && model.requests.isEmpty)
  }

  @Test func everyActivationPurgesLeftoverPlaintext() async {
    let core = ScriptedCore(steps: [])
    let model = makeModel(core)
    await model.start()
    await model.activate()
    await model.activate()
    #expect(core.purges == 3)
  }

  @Test func lockedRestoreBacksOffAndStopsWhenCancelled() async throws {
    let core = ScriptedCore(steps: [], restore: .failure(.ProtectedDataUnavailable))
    let model = makeModel(core)
    let restoring = Task { await model.restoreSession() }
    try await Task.sleep(for: .milliseconds(300))
    restoring.cancel()
    await restoring.value
    #expect(core.restores == 1, "protected data reports available in tests, so the retry must wait")
    #expect(model.startupProblem?.kind == .locked)
  }
}

enum TestImages {
  static func encoded(_ type: UTType) throws -> Data {
    let image = UIGraphicsImageRenderer(size: CGSize(width: 8, height: 8)).image { context in
      UIColor.systemTeal.setFill()
      context.fill(CGRect(x: 0, y: 0, width: 8, height: 8))
    }
    let data = NSMutableData()
    let destination = try #require(CGImageDestinationCreateWithData(data, type.identifier as CFString, 1, nil))
    CGImageDestinationAddImage(destination, try #require(image.cgImage), nil)
    try #require(CGImageDestinationFinalize(destination))
    return data as Data
  }

  static func jpeg(width: Int, height: Int, orientation: Int, withGPS: Bool = false) throws -> URL {
    let format = UIGraphicsImageRendererFormat()
    format.scale = 1
    let image = UIGraphicsImageRenderer(size: CGSize(width: width, height: height), format: format).image { context in
      UIColor.systemOrange.setFill()
      context.fill(CGRect(x: 0, y: 0, width: width, height: height))
    }
    let url = URL.temporaryDirectory.appending(path: "\(UUID().uuidString).jpg")
    let destination = try #require(CGImageDestinationCreateWithURL(url as CFURL, UTType.jpeg.identifier as CFString, 1, nil))
    var properties: [CFString: Any] = [kCGImagePropertyOrientation: orientation]
    if withGPS {
      properties[kCGImagePropertyGPSDictionary] = [kCGImagePropertyGPSLatitude: 37.33, kCGImagePropertyGPSLongitude: 122.0]
    }
    CGImageDestinationAddImage(destination, try #require(image.cgImage), properties as CFDictionary)
    try #require(CGImageDestinationFinalize(destination))
    return url
  }
}

@MainActor @Suite struct SentJobJanitorTests {
  /// Delivered jobs leave the journal; one that skipped friends stays for the
  /// hold first, and failed or blocked jobs stay.
  @Test func removesDeliveredJobsAndHoldsPartialOnes() async throws {
    let core = PreviewCore(outbox: PreviewData.outbox(), latency: .zero)
    let janitor = SentJobJanitor(core: core, partialHold: .milliseconds(600))
    janitor.update(try await core.outbox())

    let ids = { try await core.outbox().map(\.jobId) }
    try await Self.waitUntil { try await !ids().contains("j-3") }
    #expect(try await ids().contains("j-4"), "a partial delivery stays for the hold")
    try await Self.waitUntil { try await !ids().contains("j-4") }
    #expect(try await Set(ids()) == ["j-1", "j-2", "j-5"])
  }

  private static func waitUntil(_ condition: () async throws -> Bool) async throws {
    let deadline = ContinuousClock.now + .seconds(5)
    while try await !condition() {
      guard ContinuousClock.now < deadline else {
        Issue.record("timed out")
        return
      }
      try await Task.sleep(for: .milliseconds(20))
    }
  }
}
