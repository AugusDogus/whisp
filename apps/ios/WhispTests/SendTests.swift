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
  /// The camera returns HEIC on most devices; the file name must say so.
  @Test func namesCapturesAfterTheirEncodedFormat() throws {
    let jpeg = try Data(contentsOf: TestImages.jpeg(width: 8, height: 8, orientation: 1))
    let heic = try TestImages.encoded(.heic)
    #expect(CaptureStore.fileExtension(for: jpeg) == "jpeg")
    #expect(CaptureStore.fileExtension(for: heic) == "heic")
    #expect(CaptureStore.fileExtension(for: Data("not an image".utf8)) == nil)
  }
}

@Suite @MainActor struct AppFlowTests {
  @Test func startRestoresSessionAndLoadsFriendsAndInbox() async throws {
    let core = PreviewCore(latency: .zero)
    let model = AppModel(core: core, sends: InProcessSends(core: core), camera: CameraModel(source: .sample), directories: nil)

    await model.start()
    try await waitUntil { model.friends.value != nil && !model.inbox.isEmpty }

    #expect(model.account == PreviewData.account)
    #expect(model.friends.value?.count == PreviewData.friends.count)
    #expect(model.unreadCount == 3)
  }

  @Test func notImplementedFriendsBecomeAFailedLoadable() async throws {
    let core = PreviewCore(behavior: .notImplemented, latency: .zero)
    let model = AppModel(core: core, sends: InProcessSends(core: core), camera: CameraModel(source: .sample), directories: nil)

    await model.start()
    try await waitUntil { model.friends.problem != nil }

    #expect(model.friends.problem?.kind == .unavailable)
  }

  @Test func viewerAcknowledgesOnlyAfterDisplayAndDeletesPlaintextOnClose() async throws {
    let core = PreviewCore(latency: .zero)
    let item = PreviewData.inbox()[0]
    let viewer = ViewerModel(request: ViewerRequest(item: item, senderName: "Maya", senderImageURL: nil), core: core)

    await viewer.open()
    guard case .showing = viewer.phase else {
      Issue.record("expected the photo to be showing")
      return
    }
    #expect(try await core.refreshInbox().contains { $0.deliveryId == item.deliveryId }, "opening must not mark read")

    await viewer.didDisplay()
    #expect(try await !core.refreshInbox().contains { $0.deliveryId == item.deliveryId })

    let opened = try await core.openWhisp(deliveryId: PreviewData.inbox()[1].deliveryId)
    let second = ViewerModel(
      request: ViewerRequest(item: PreviewData.inbox()[1], senderName: "Maya", senderImageURL: nil), core: core)
    await second.open()
    await second.close()
    #expect(!FileManager.default.fileExists(atPath: opened.plaintextPath))
  }

  @Test func sendQueuesTheCaptureAndClearsIt() async throws {
    let core = PreviewCore(latency: .zero)
    let model = AppModel(core: core, sends: InProcessSends(core: core), camera: CameraModel(source: .sample), directories: nil)
    await model.start()
    await model.camera.start()
    try await model.camera.shoot()
    let capture = try #require(model.camera.capture)

    try await model.send(capture, to: ["u-maya"])

    #expect(model.camera.capture == nil)
    #expect(!FileManager.default.fileExists(atPath: capture.fileURL.path(percentEncoded: false)))
    try await waitUntil { model.outbox.first?.status == .sent }
  }

  @Test func signOutDropsTheCaptureAndClosesProfile() async throws {
    let core = PreviewCore(latency: .zero)
    let model = AppModel(core: core, sends: InProcessSends(core: core), camera: CameraModel(source: .sample), directories: nil)
    await model.start()
    try await waitUntil { model.account != nil }
    await model.camera.start()
    try await model.camera.shoot()
    let capture = try #require(model.camera.capture)
    model.router.showingProfile = true

    try await model.signOut()
    try await waitUntil { model.session == .signedOut }

    #expect(model.camera.capture == nil)
    #expect(!FileManager.default.fileExists(atPath: capture.fileURL.path(percentEncoded: false)))
    #expect(!model.router.showingProfile)
  }

  @Test func everyActivationPurgesLeftoverPlaintext() async {
    let core = ScriptedCore(steps: [])
    let model = AppModel(core: core, sends: InProcessSends(core: core), camera: CameraModel(source: .sample), directories: nil)
    await model.start()
    await model.activate()
    await model.activate()
    #expect(core.purges == 3)
  }

  @Test func lockedRestoreBacksOffAndStopsWhenCancelled() async throws {
    let core = ScriptedCore(steps: [], restore: .failure(.ProtectedDataUnavailable))
    let model = AppModel(core: core, sends: InProcessSends(core: core), camera: CameraModel(source: .sample), directories: nil)
    let restoring = Task { await model.restoreSession() }
    try await Task.sleep(for: .milliseconds(300))
    restoring.cancel()
    await restoring.value
    #expect(core.restores == 1, "protected data reports available in tests, so the retry must wait")
    #expect(model.startupProblem?.kind == .locked)
  }

  private func waitUntil(timeout: Duration = .seconds(5), _ condition: () -> Bool) async throws {
    let deadline = ContinuousClock.now + timeout
    while !condition() {
      guard ContinuousClock.now < deadline else {
        Issue.record("condition not met within \(timeout)")
        return
      }
      try await Task.sleep(for: .milliseconds(20))
    }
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

/// Returns scripted `advanceSend` results, then `NotImplemented` like today's stubs.
final class ScriptedCore: WhispCoreProtocol {
  private let steps: Mutex<[Result<SendStep, CoreError>]>
  private let recorded = Mutex<[SendInterruption]>([])
  private let interruptionStep: SendStep
  private let restore: Result<SessionState, CoreError>
  private let counts = Mutex((purges: 0, restores: 0))

  init(
    steps: [Result<SendStep, CoreError>], interruptionStep: SendStep = .blocked(reason: "interrupted"),
    restore: Result<SessionState, CoreError> = .success(.signedOut)
  ) {
    self.steps = Mutex(steps)
    self.interruptionStep = interruptionStep
    self.restore = restore
  }

  var interruptions: [SendInterruption] { recorded.withLock { $0 } }
  var purges: Int { counts.withLock { $0.purges } }
  var restores: Int { counts.withLock { $0.restores } }

  func advanceSend(jobId: String) async throws -> SendStep {
    let next = steps.withLock { $0.isEmpty ? nil : $0.removeFirst() }
    guard let next else { throw CoreError.NotImplemented(operation: "advance_send") }
    return try next.get()
  }

  func reportSendInterruption(jobId: String, reason: SendInterruption) async throws -> SendStep {
    recorded.withLock { $0.append(reason) }
    return interruptionStep
  }

  private func stub(_ operation: String) -> CoreError { .NotImplemented(operation: operation) }
  func acknowledgeViewed(deliveryId: String) async throws { throw stub("acknowledge_viewed") }
  func beginSignIn(provider: AuthProvider) async throws -> SignInRequest { throw stub("begin_sign_in") }
  func completeSignIn(callbackUrl: String) async throws -> Account { throw stub("complete_sign_in") }
  func currentAccount() async throws -> Account { throw stub("current_account") }
  func dismissSend(jobId: String) async throws { throw stub("dismiss_send") }
  func enqueueSend(request: SendRequest) async throws -> String { throw stub("enqueue_send") }
  func friends() async throws -> [Friend] { throw stub("friends") }
  func openWhisp(deliveryId: String) async throws -> OpenedWhisp { throw stub("open_whisp") }
  func outbox() async throws -> [OutboxItem] { throw stub("outbox") }
  func prepareDevice() async throws -> DeviceInfo { throw stub("prepare_device") }
  func purgePlaintext() throws { counts.withLock { $0.purges += 1 } }
  func recordTransferResult(transferTag: String, outcome: TransferOutcome) throws {}
  func refreshInbox() async throws -> [InboxItem] { throw stub("refresh_inbox") }
  func releaseWhisp(deliveryId: String) async throws {}
  func restoreSession() async throws -> SessionState {
    counts.withLock { $0.restores += 1 }
    return try restore.get()
  }
  func retrySend(jobId: String) async throws { throw stub("retry_send") }
  func sessionState() -> SessionState { .signedOut }
  func signOut() async throws {}
  func subscribeInbox(listener: any InboxListener) -> Subscription { Subscription(noHandle: .init()) }
  func subscribeOutbox(listener: any OutboxListener) -> Subscription { Subscription(noHandle: .init()) }
  func subscribeSession(listener: any SessionListener) -> Subscription { Subscription(noHandle: .init()) }
}
