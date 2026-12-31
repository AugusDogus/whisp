@preconcurrency import AVFoundation
import Observation
import os
import UIKit
import WhispCore

/// Camera state for the home screen.
@Observable @MainActor
final class CameraModel {
  enum Status: Equatable {
    case idle
    case starting
    case running
    case denied
    case unavailable
    case failed(Problem)
  }

  /// Where frames come from: the real camera, or a rendered stand-in for
  /// previews, tests, and the Simulator demo.
  enum Source {
    case live(CaptureEngine)
    case sample
  }

  let source: Source
  private(set) var status: Status = .idle
  /// True while iOS has paused the camera (e.g. iPad Split View or an incoming call).
  private(set) var isInterrupted = false
  /// A quick round trip through another tab can start a new session before
  /// the previous start returns from AVFoundation.
  @ObservationIgnored private var sessionGeneration = 0
  private(set) var position: CameraPosition = .back
  private(set) var lens: CameraLens?
  var hasFlash: Bool { lens?.hasFlash ?? false }
  var flash: FlashMode = .off
  private(set) var isCapturing = false
  private(set) var capture: Capture?
  /// The username of a whisp code in the viewfinder; cleared 1.5 s after it was last seen.
  private(set) var viewfinderCode: String?
  @ObservationIgnored private var codeLastSeen = ContinuousClock.now
  @ObservationIgnored private var codeExpiry: Task<Void, Never>?
  @ObservationIgnored private var codeWatch: Task<Void, Never>?
  @ObservationIgnored private var sessionWatch: Task<Void, Never>?
  /// A whisp code found in a photo, and which capture it was in.
  private var friendCode: (capture: UUID, username: String)?
  /// The username of a whisp code in the photo under review.
  var capturedFriendCode: String? {
    guard let friendCode, friendCode.capture == capture?.id else { return nil }
    return friendCode.username
  }
  /// Increments on every shutter press, for haptics and the shutter flash.
  private(set) var shutterCount = 0
  /// When the current video recording started; nil while not recording.
  private(set) var recordingStarted: Date?
  /// Current zoom factor (1 = the wide lens), driven by pinching or dragging
  /// the shutter up.
  private(set) var zoom: CGFloat = 1
  /// The widest zoom the camera offers: 0.5 with an ultra wide lens.
  var minZoom: CGFloat { lens?.minZoom ?? 1 }

  /// A recording start in flight (microphone prompt, camera hop), and
  /// whether the shutter was released during it.
  private enum PendingStart { case starting, stopRequested }

  @ObservationIgnored private var recordingDone: Task<Void, Never>?
  @ObservationIgnored private var pendingStart: PendingStart?
  @ObservationIgnored private var sampleStop: AsyncStream<Void>.Continuation?
  /// Where the last used camera is remembered (Expo `camera.preferredPosition`).
  @ObservationIgnored private let preferences: UserDefaults?
  private static let positionKey = "whisp.camera.position"

  var isRecording: Bool { recordingStarted != nil }

  /// The sample source's frame: what its viewfinder shows and its next
  /// capture is. Moves on after each capture, as a scene would.
  private(set) var sampleSeed = 0

  init(source: Source, preferences: UserDefaults? = nil) {
    self.source = source
    self.preferences = preferences
    if preferences?.string(forKey: Self.positionKey) == "front" { position = .front }
  }

  static func live() -> CameraModel {
    CameraModel(source: .live(CaptureEngine()), preferences: .standard)
  }

  private func remember(_ position: CameraPosition) {
    preferences?.set(position == .front ? "front" : "back", forKey: Self.positionKey)
  }

  var engine: CaptureEngine? {
    if case .live(let engine) = source { engine } else { nil }
  }

  func start() async {
    guard status != .running, status != .starting else { return }
    guard case .live(let engine) = source else {
      adopt(CameraLens(hasFlash: true, minZoom: 1))
      status = .running
      return
    }
    guard CaptureEngine.hasCamera else {
      status = .unavailable
      return
    }
    status = .starting
    let generation = sessionGeneration
    let authorized = await Self.requestAccess()
    guard generation == sessionGeneration else { return }
    guard authorized else {
      status = .denied
      return
    }
    do {
      Observability.breadcrumb("camera starting")
      let lens = try await engine.start(position: position, zoom: zoom)
      guard generation == sessionGeneration else { return }
      adopt(lens)
      status = .running
      Observability.breadcrumb("camera ready")
      if codeWatch == nil {
        codeWatch = Task { [weak self] in
          for await payload in engine.codes { self?.codeInView(payload) }
        }
      }
      if sessionWatch == nil {
        sessionWatch = Task { [weak self] in
          for await event in engine.sessionEvents { await self?.handle(event) }
        }
      }
    } catch {
      guard generation == sessionGeneration else { return }
      Observability.record(error, during: "initialize camera")
      Logger.camera.error("Starting the camera failed: \(error.localizedDescription, privacy: .private)")
      status = .failed(Problem(kind: .failure, title: "Camera unavailable", message: error.localizedDescription))
    }
  }

  func stop() async {
    guard status == .running || status == .starting else { return }
    sessionGeneration += 1
    status = .idle
    isInterrupted = false
    guard case .live(let engine) = source else { return }
    Observability.breadcrumb("camera stopping")
    await engine.stop()
    Observability.breadcrumb("camera stopped")
    await recordingDone?.value
  }

  /// Applies a capture-session interruption or recovery event from AVFoundation.
  func handle(_ event: CaptureEngine.SessionEvent) async {
    switch event {
    case .interrupted:
      isInterrupted = true
      if isRecording { await stopRecording() }
    case .interruptionEnded:
      isInterrupted = false
      if status == .running, case .live(let engine) = source {
        await engine.resumeIfNeeded(zoom: zoom)
      }
    case .runtimeError(let shouldRestart):
      if shouldRestart, status == .running, !isInterrupted, case .live(let engine) = source {
        await engine.resumeIfNeeded(zoom: zoom)
      }
    }
  }

  func flip() async {
    let next = position.flipped
    guard case .live(let engine) = source else {
      position = next
      remember(next)
      zoom = 1
      return
    }
    guard !isRecording else { return }
    do {
      adopt(try await engine.switchTo(next))
      position = next
      remember(next)
      zoom = 1
    } catch {
      Observability.record(error, during: "switch camera")
      Logger.camera.error("Switching cameras failed: \(error.localizedDescription, privacy: .private)")
    }
  }

  func shoot() async throws {
    guard !isCapturing, !isInterrupted, capture == nil, status == .running else { return }
    isCapturing = true
    shutterCount += 1
    defer { isCapturing = false }
    let data: Data
    switch source {
    case .live(let engine):
      data = try await engine.capture(flash: flash, rotation: CameraRotation.current())
    case .sample:
      guard let sample = SampleArtwork.photo(seed: sampleSeed) else {
        throw CaptureEngineError.captureFailed("sample rendering failed")
      }
      data = sample
      sampleSeed += 1
    }
    let photo = try await CaptureStore.storePhoto(data)
    capture = photo
    guard case .photo(let image) = photo.media, let pixels = image.cgImage else { return }
    Task { [id = photo.id] in
      guard let username = await FriendCodeReader.username(in: pixels), capture?.id == id else { return }
      friendCode = (id, username)
    }
  }

  /// Starts a video while the shutter is held. The microphone is requested
  /// on first use; without it the video is silent. A `stopRecording()` while
  /// this is still starting cancels or ends the recording.
  func startRecording() async throws {
    guard !isCapturing, !isInterrupted, capture == nil, status == .running, recordingStarted == nil, recordingDone == nil else {
      return
    }
    isCapturing = true
    pendingStart = .starting
    defer {
      isCapturing = false
      pendingStart = nil
    }
    let url = try CaptureStore.newFile(extension: "mov")
    let recorded: Task<URL, any Error>
    switch source {
    case .live(let engine):
      // The engine attaches the microphone for the recording once granted.
      if AVCaptureDevice.authorizationStatus(for: .audio) == .notDetermined {
        _ = await AVCaptureDevice.requestAccess(for: .audio)
      }
      // Released during the microphone prompt: nothing was recorded yet.
      guard pendingStart == .starting else { return }
      recorded = try await engine.startRecording(
        to: url, torch: flash == .on && position == .back, rotation: CameraRotation.current())
    case .sample:
      // Like the engine, starting suspends.
      await Task.yield()
      guard pendingStart == .starting else { return }
      let (stop, stopper) = AsyncStream<Void>.makeStream()
      sampleStop = stopper
      let seed = sampleSeed
      sampleSeed += 1
      recorded = Task {
        for await _ in stop { break }
        try await SampleArtwork.writeVideo(to: url, seed: seed)
        return url
      }
    }
    shutterCount += 1
    recordingStarted = .now
    recordingDone = Task { await self.complete(recorded, url: url) }
    // Released while the camera was starting the file.
    if pendingStart == .stopRequested { await stopRecording() }
  }

  /// Ends the recording and shows it for review. Waits until the file is final.
  func stopRecording() async {
    guard recordingStarted != nil else {
      if pendingStart == .starting { pendingStart = .stopRequested }
      return
    }
    switch source {
    case .live(let engine): await engine.stopRecording()
    case .sample:
      sampleStop?.yield()
      sampleStop?.finish()
      sampleStop = nil
    }
    await recordingDone?.value
  }

  /// Most recent recording failure, shown by the camera screen.
  private(set) var recordingProblem: Problem?

  func clearRecordingProblem() { recordingProblem = nil }

  private func complete(_ recorded: Task<URL, any Error>, url: URL) async {
    defer {
      recordingStarted = nil
      recordingDone = nil
    }
    do {
      let url = try await recorded.value
      let media = try await CaptureStore.videoMedia(url)
      guard capture == nil else {
        CaptureStore.remove(url)
        return
      }
      capture = Capture(fileURL: url, media: media)
    } catch {
      CaptureStore.remove(url)
      Observability.record(error, during: "record video")
      Logger.camera.error("Recording failed: \(error.localizedDescription, privacy: .private)")
      recordingProblem = Problem(kind: .failure, title: "Video not recorded", message: error.localizedDescription)
    }
  }

  /// Highest zoom factor offered, whatever the camera supports beyond it.
  nonisolated static let maxZoom: CGFloat = 10

  private func adopt(_ lens: CameraLens) {
    self.lens = lens
    zoom = min(max(zoom, minZoom), Self.maxZoom)
  }

  /// The zoom buttons: 0.5 when there is an ultra wide lens, then 1 and 2.
  nonisolated static func zoomStops(minZoom: CGFloat) -> [CGFloat] {
    (minZoom < 1 ? [0.5] : []) + [1, 2]
  }

  /// The stop a zoom factor is at or past (the button that shows the live value).
  nonisolated static func activeStop(for zoom: CGFloat, in stops: [CGFloat]) -> CGFloat {
    stops.last { zoom >= $0 - 0.01 } ?? stops.first ?? 1
  }

  /// Sets the zoom factor (clamped by the camera).
  func setZoom(_ factor: CGFloat) {
    zoom = min(max(minZoom, factor), Self.maxZoom)
    if case .live(let engine) = source {
      let value = zoom
      Task { await engine.zoom(to: value) }
    }
  }

  /// Focuses and meters at `point` in capture-device coordinates.
  func focus(at point: CGPoint) {
    guard case .live(let engine) = source, status == .running, capture == nil else { return }
    Task { await engine.focus(at: point) }
  }

  /// A QR payload the viewfinder read. Only whisp codes count, and only while
  /// the viewfinder is idle: not reviewing, recording or taking a photo.
  func codeInView(_ payload: String) {
    guard capture == nil, !isRecording, !isCapturing, let username = parseAddFriendLink(link: payload) else { return }
    codeLastSeen = .now
    if viewfinderCode != username { viewfinderCode = username }
    guard codeExpiry == nil else { return }
    codeExpiry = Task { [weak self] in
      while let self, !Task.isCancelled {
        try? await Task.sleep(for: .milliseconds(500))
        if .now - self.codeLastSeen > .milliseconds(1500) || self.capture != nil || self.isRecording {
          self.viewfinderCode = nil
          self.codeExpiry = nil
          return
        }
      }
    }
  }

  /// Drops the capture and deletes its file. Stops a recording in progress.
  func discard() {
    if isRecording {
      Task {
        await stopRecording()
        discard()
      }
    }
    guard let capture else { return }
    self.capture = nil
    CaptureStore.remove(capture.fileURL)
  }

  /// Replaces the capture with a version that has captions drawn in.
  func replace(with rendered: Capture) {
    if let capture, capture.fileURL != rendered.fileURL { CaptureStore.remove(capture.fileURL) }
    capture = rendered
  }

  /// Shows a capture without taking one (previews and snapshots), with the
  /// username of a whisp code in it.
  func present(_ capture: Capture, friendCode: String? = nil) {
    self.capture = capture
    self.friendCode = friendCode.map { (capture.id, $0) }
    status = .running
  }

  private static func requestAccess() async -> Bool {
    switch AVCaptureDevice.authorizationStatus(for: .video) {
    case .authorized: true
    case .notDetermined: await AVCaptureDevice.requestAccess(for: .video)
    default: false
    }
  }
}
