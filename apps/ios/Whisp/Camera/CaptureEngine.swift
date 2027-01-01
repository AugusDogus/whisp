@preconcurrency import AVFoundation
import os

enum CameraPosition: Sendable {
  case back, front

  var flipped: CameraPosition { self == .back ? .front : .back }
  var device: AVCaptureDevice.Position { self == .back ? .back : .front }
}

enum FlashMode: Sendable, CaseIterable {
  case off, auto, on

  var next: FlashMode {
    switch self {
    case .off: .auto
    case .auto: .on
    case .on: .off
    }
  }

  var systemImage: String {
    switch self {
    case .off: "bolt.slash.fill"
    case .auto: "bolt.badge.automatic.fill"
    case .on: "bolt.fill"
    }
  }

  var accessibilityValue: String {
    switch self {
    case .off: "Off"
    case .auto: "Automatic"
    case .on: "On"
    }
  }
}

enum CaptureEngineError: Error, LocalizedError {
  case noCamera
  case cannotAddInput
  case cannotAddOutput
  case captureFailed(String)
  case recordingFailed(String)

  var errorDescription: String? {
    switch self {
    case .noCamera: "This device has no camera whisp can use."
    case .cannotAddInput: "The camera is in use by something else. Close other camera apps and try again."
    case .cannotAddOutput: "The camera couldn't be set up for photos and videos."
    case .captureFailed(let reason): "The photo couldn't be taken (\(reason)). Try again."
    case .recordingFailed(let reason): "The video couldn't be recorded (\(reason)). Try again."
    }
  }
}

/// What the active camera offers the controls.
struct CameraLens: Equatable, Sendable {
  let hasFlash: Bool
  /// The widest zoom: 0.5 with an ultra wide lens, else 1.
  let minZoom: CGFloat
}

/// Owns the `AVCaptureSession`. Every session mutation and the blocking
/// `startRunning`/`stopRunning` calls run on the actor's private serial queue,
/// never the main thread.
actor CaptureEngine {
  enum SessionEvent: Equatable, Sendable {
    case interrupted
    case interruptionEnded
    case runtimeError(shouldRestart: Bool)
  }

  private nonisolated let queue = DispatchSerialQueue(label: "whisp.chat.camera", qos: .userInitiated)
  nonisolated var unownedExecutor: UnownedSerialExecutor { queue.asUnownedSerialExecutor() }

  /// Handed to the preview layer on the main thread, which AVFoundation supports.
  nonisolated let session = AVCaptureSession()
  private let photoOutput = AVCapturePhotoOutput()
  private let movieOutput = AVCaptureMovieFileOutput()
  /// Reads QR codes from the frames the session already captures, as the
  /// system Camera does: no extra stream and no frames in the app.
  private let codeOutput = AVCaptureMetadataOutput()
  private nonisolated let codeReader = CodeReader()
  private nonisolated let sessionObserver: SessionObserver
  /// QR payloads in view, a few times a second while one is.
  nonisolated var codes: AsyncStream<String> { codeReader.codes }
  /// System camera interruption and recovery events for `session`.
  nonisolated var sessionEvents: AsyncStream<SessionEvent> { sessionObserver.events }
  private var input: AVCaptureDeviceInput?
  /// The device zoom factor that is the wide lens's 1x: above 1 on a virtual
  /// camera that starts at its ultra wide lens, 1 otherwise.
  private var wideFactor: CGFloat = 1
  private var audioInput: AVCaptureDeviceInput?
  private var isConfigured = false
  private var inFlight: PhotoCaptureDelegate?
  private var recording: MovieRecordingDelegate?
  /// Set by a stop, which can arrive before the output starts the file.
  private var stopRequested = false

  init() {
    sessionObserver = SessionObserver(session: session)
  }

  /// Longest video a hold on the shutter records.
  static let maxRecordingDuration = CMTime(seconds: 60, preferredTimescale: 600)

  static var hasCamera: Bool {
    AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .unspecified) != nil
  }

  /// Configures on first use, then starts the session. Returns what the
  /// active camera offers.
  func start(position: CameraPosition, zoom factor: CGFloat) throws -> CameraLens {
    if !isConfigured {
      session.beginConfiguration()
      defer { session.commitConfiguration() }
      // `.high` serves both outputs, so a hold can switch to video instantly.
      // Photos are downscaled to 1280 px before sending anyway.
      session.sessionPreset = .high
      try attachInput(position)
      guard session.canAddOutput(photoOutput), session.canAddOutput(movieOutput) else {
        throw CaptureEngineError.cannotAddOutput
      }
      session.addOutput(photoOutput)
      session.addOutput(movieOutput)
      movieOutput.maxRecordedDuration = Self.maxRecordingDuration
      // Types can only be set once the output is in the session. Without it,
      // codes are still found in photos you take.
      if session.canAddOutput(codeOutput) {
        session.addOutput(codeOutput)
        if codeOutput.availableMetadataObjectTypes.contains(.qr) { codeOutput.metadataObjectTypes = [.qr] }
        codeOutput.setMetadataObjectsDelegate(codeReader, queue: codeReader.queue)
      }
      photoOutput.maxPhotoQualityPrioritization = .balanced
      // The microphone is attached only while recording (AppAudioSession),
      // so the preview neither shows the mic indicator nor stops music.
      session.automaticallyConfiguresApplicationAudioSession = false
      isConfigured = true
    }
    if !session.isRunning {
      zoom(to: factor)
      session.startRunning()
    }
    return lens
  }

  /// The active camera's flash, and how far out it zooms (0.5 with an ultra wide lens).
  private var lens: CameraLens {
    CameraLens(hasFlash: input?.device.hasFlash ?? false, minZoom: 1 / wideFactor)
  }

  func stop() {
    stopRecording()
    if session.isRunning { session.stopRunning() }
  }

  /// Restarts the capture session after a system interruption or media-services reset.
  func resumeIfNeeded(zoom factor: CGFloat) {
    guard isConfigured, !session.isRunning else { return }
    zoom(to: factor)
    session.startRunning()
  }

  /// Adds the microphone for one recording when access is granted; videos
  /// without it are silent.
  private func attachMicrophoneIfAllowed() {
    guard audioInput == nil, AVCaptureDevice.authorizationStatus(for: .audio) == .authorized,
      let microphone = AVCaptureDevice.default(for: .audio),
      let input = try? AVCaptureDeviceInput(device: microphone),
      AppAudioSession.beginRecording()
    else { return }
    session.beginConfiguration()
    defer { session.commitConfiguration() }
    guard session.canAddInput(input) else {
      AppAudioSession.end()
      return
    }
    session.addInput(input)
    audioInput = input
  }

  private func detachMicrophone() {
    guard let audioInput else { return }
    session.beginConfiguration()
    session.removeInput(audioInput)
    session.commitConfiguration()
    self.audioInput = nil
    AppAudioSession.end()
  }

  /// Starts recording into `url`. The returned task finishes when recording
  /// stops (by `stopRecording`, the duration limit, or an interruption).
  func startRecording(to url: URL, torch: Bool, rotation: CGFloat) throws -> Task<URL, any Error> {
    guard !movieOutput.isRecording else { throw CaptureEngineError.recordingFailed("already recording") }
    if let connection = movieOutput.connection(with: .video) {
      if connection.isVideoRotationAngleSupported(rotation) { connection.videoRotationAngle = rotation }
      if connection.isVideoMirroringSupported {
        connection.automaticallyAdjustsVideoMirroring = false
        connection.isVideoMirrored = input?.device.position == .front
      }
    }
    attachMicrophoneIfAllowed()
    setTorch(torch)
    let (stream, continuation) = AsyncThrowingStream<URL, any Error>.makeStream()
    let delegate = MovieRecordingDelegate(continuation) { [weak self] delegate in
      Task { [weak self] in await self?.didStart(delegate) }
    }
    recording = delegate
    stopRequested = false
    movieOutput.startRecording(to: url, recordingDelegate: delegate)
    return Task {
      defer { finishRecording() }
      for try await url in stream { return url }
      throw CaptureEngineError.recordingFailed("no file")
    }
  }

  func stopRecording() {
    guard recording != nil else { return }
    stopRequested = true
    if movieOutput.isRecording { movieOutput.stopRecording() }
  }

  private func didStart(_ delegate: MovieRecordingDelegate) {
    guard recording === delegate, stopRequested, movieOutput.isRecording else { return }
    movieOutput.stopRecording()
  }

  private func finishRecording() {
    recording = nil
    stopRequested = false
    setTorch(false)
    detachMicrophone()
  }

  private func setTorch(_ on: Bool) {
    guard let device = input?.device, device.hasTorch, device.isTorchModeSupported(on ? .on : .off) else { return }
    do {
      try device.lockForConfiguration()
      device.torchMode = on ? .on : .off
      device.unlockForConfiguration()
    } catch {
      Logger.camera.notice("Torch unavailable: \(error.localizedDescription, privacy: .private)")
    }
  }

  /// Zoom factor (1 = the wide lens) clamped to what the active camera supports.
  func zoom(to factor: CGFloat) {
    guard let device = input?.device else { return }
    let clamped = min(
      max(factor * wideFactor, device.minAvailableVideoZoomFactor),
      min(device.maxAvailableVideoZoomFactor, CameraModel.maxZoom * wideFactor))
    guard device.videoZoomFactor != clamped else { return }
    do {
      try device.lockForConfiguration()
      device.videoZoomFactor = clamped
      device.unlockForConfiguration()
    } catch {
      Logger.camera.notice("Zoom unavailable: \(error.localizedDescription, privacy: .private)")
    }
  }

  /// Focuses and meters at `point` (capture-device coordinates, 0...1), then
  /// keeps adjusting there.
  func focus(at point: CGPoint) {
    guard let device = input?.device else { return }
    do {
      try device.lockForConfiguration()
      if device.isFocusPointOfInterestSupported, device.isFocusModeSupported(.continuousAutoFocus) {
        device.focusPointOfInterest = point
        device.focusMode = .continuousAutoFocus
      }
      if device.isExposurePointOfInterestSupported, device.isExposureModeSupported(.continuousAutoExposure) {
        device.exposurePointOfInterest = point
        device.exposureMode = .continuousAutoExposure
      }
      device.unlockForConfiguration()
    } catch {
      Logger.camera.notice("Focus unavailable: \(error.localizedDescription, privacy: .private)")
    }
  }

  /// Switches cameras and returns what the new one offers.
  func switchTo(_ position: CameraPosition) throws -> CameraLens {
    session.beginConfiguration()
    defer { session.commitConfiguration() }
    try attachInput(position)
    return lens
  }

  /// Captures a photo upright for `rotation` (see `CameraRotation`) and
  /// returns its encoded data: HEIC where the device supports it (the
  /// `AVCapturePhotoSettings()` default), else JPEG.
  func capture(flash: FlashMode, rotation: CGFloat) async throws -> Data {
    let settings = AVCapturePhotoSettings()
    let supported = photoOutput.supportedFlashModes
    let requested: AVCaptureDevice.FlashMode =
      switch flash {
      case .off: .off
      case .auto: .auto
      case .on: .on
      }
    settings.flashMode = supported.contains(requested) ? requested : .off
    settings.photoQualityPrioritization = .balanced
    if let connection = photoOutput.connection(with: .video) {
      if connection.isVideoRotationAngleSupported(rotation) { connection.videoRotationAngle = rotation }
      if connection.isVideoMirroringSupported {
        connection.automaticallyAdjustsVideoMirroring = false
        connection.isVideoMirrored = input?.device.position == .front
      }
    }
    defer { inFlight = nil }
    return try await withCheckedThrowingContinuation { continuation in
      let delegate = PhotoCaptureDelegate(continuation)
      inFlight = delegate
      photoOutput.capturePhoto(with: settings, delegate: delegate)
    }
  }

  /// The back camera prefers a virtual camera with an ultra wide lens (for
  /// 0.5x), falling back to the wide lens; the front camera is its wide lens.
  private func attachInput(_ position: CameraPosition) throws {
    let types: [AVCaptureDevice.DeviceType] =
      position == .back ? [.builtInTripleCamera, .builtInDualWideCamera, .builtInWideAngleCamera] : [.builtInWideAngleCamera]
    let found = AVCaptureDevice.DiscoverySession(deviceTypes: types, mediaType: .video, position: position.device).devices
    guard let device = types.lazy.compactMap({ type in found.first { $0.deviceType == type } }).first else {
      throw CaptureEngineError.noCamera
    }
    let newInput = try AVCaptureDeviceInput(device: device)
    if let input { session.removeInput(input) }
    guard session.canAddInput(newInput) else {
      if let input { session.addInput(input) }
      throw CaptureEngineError.cannotAddInput
    }
    session.addInput(newInput)
    input = newInput
    let hasUltraWide = device.constituentDevices.contains { $0.deviceType == .builtInUltraWideCamera }
    wideFactor = hasUltraWide ? CGFloat(device.virtualDeviceSwitchOverVideoZoomFactors.first?.doubleValue ?? 1) : 1
    // A virtual camera starts at its ultra wide lens: open at the wide lens's 1x.
    if wideFactor > 1, (try? device.lockForConfiguration()) != nil {
      device.videoZoomFactor = wideFactor
      device.unlockForConfiguration()
    }
    // Expo offered a manual night-mode toggle; the system boost decides instead.
    if device.isLowLightBoostSupported, (try? device.lockForConfiguration()) != nil {
      device.automaticallyEnablesLowLightBoostWhenAvailable = true
      device.unlockForConfiguration()
    }
  }
}

private final class PhotoCaptureDelegate: NSObject, AVCapturePhotoCaptureDelegate {
  private let continuation: CheckedContinuation<Data, any Error>

  init(_ continuation: CheckedContinuation<Data, any Error>) {
    self.continuation = continuation
  }

  func photoOutput(_ output: AVCapturePhotoOutput, didFinishProcessingPhoto photo: AVCapturePhoto, error: (any Error)?) {
    if let error {
      continuation.resume(throwing: CaptureEngineError.captureFailed(error.localizedDescription))
    } else if let data = photo.fileDataRepresentation() {
      continuation.resume(returning: data)
    } else {
      continuation.resume(throwing: CaptureEngineError.captureFailed("no image data"))
    }
  }
}

private final class MovieRecordingDelegate: NSObject, AVCaptureFileOutputRecordingDelegate, Sendable {
  private let continuation: AsyncThrowingStream<URL, any Error>.Continuation
  private let onStart: @Sendable (MovieRecordingDelegate) -> Void

  init(
    _ continuation: AsyncThrowingStream<URL, any Error>.Continuation,
    onStart: @escaping @Sendable (MovieRecordingDelegate) -> Void
  ) {
    self.continuation = continuation
    self.onStart = onStart
  }

  func fileOutput(_ output: AVCaptureFileOutput, didStartRecordingTo fileURL: URL, from connections: [AVCaptureConnection]) {
    onStart(self)
  }

  func fileOutput(
    _ output: AVCaptureFileOutput, didFinishRecordingTo outputFileURL: URL, from connections: [AVCaptureConnection],
    error: (any Error)?
  ) {
    // Hitting the duration limit reports an error but the file is complete.
    let finished = (error as NSError?)?.userInfo[AVErrorRecordingSuccessfullyFinishedKey] as? Bool
    if error == nil || finished == true {
      continuation.yield(outputFileURL)
      continuation.finish()
    } else {
      continuation.finish(throwing: CaptureEngineError.recordingFailed(error?.localizedDescription ?? "unknown error"))
    }
  }
}

/// Passes on QR payloads from the metadata output, each at most every 250 ms.
private final class CodeReader: NSObject, AVCaptureMetadataOutputObjectsDelegate, Sendable {
  let queue = DispatchQueue(label: "whisp.chat.camera.codes", qos: .utility)
  let codes: AsyncStream<String>
  private let continuation: AsyncStream<String>.Continuation
  private let last = OSAllocatedUnfairLock<(payload: String, at: ContinuousClock.Instant)?>(initialState: nil)

  override init() {
    (codes, continuation) = AsyncStream.makeStream(bufferingPolicy: .bufferingNewest(1))
  }

  func metadataOutput(
    _ output: AVCaptureMetadataOutput, didOutput metadataObjects: [AVMetadataObject], from connection: AVCaptureConnection
  ) {
    let now = ContinuousClock.now
    for case let code as AVMetadataMachineReadableCodeObject in metadataObjects {
      guard let payload = code.stringValue else { continue }
      let fresh = last.withLock { last in
        if let last, last.payload == payload, now - last.at < .milliseconds(250) { return false }
        last = (payload, now)
        return true
      }
      if fresh { continuation.yield(payload) }
    }
  }
}

/// Bridges `AVCaptureSession` interruption and runtime error notifications into an `AsyncStream`.
private final class SessionObserver: @unchecked Sendable {
  let events: AsyncStream<CaptureEngine.SessionEvent>
  private let continuation: AsyncStream<CaptureEngine.SessionEvent>.Continuation
  private var tokens: [any NSObjectProtocol] = []

  init(session: AVCaptureSession) {
    let (stream, continuation) = AsyncStream<CaptureEngine.SessionEvent>.makeStream(
      bufferingPolicy: .bufferingNewest(8))
    events = stream
    self.continuation = continuation
    let center = NotificationCenter.default
    tokens = [
      center.addObserver(forName: AVCaptureSession.wasInterruptedNotification, object: session, queue: nil) { _ in
        continuation.yield(.interrupted)
      },
      center.addObserver(forName: AVCaptureSession.interruptionEndedNotification, object: session, queue: nil) { _ in
        continuation.yield(.interruptionEnded)
      },
      center.addObserver(forName: AVCaptureSession.runtimeErrorNotification, object: session, queue: nil) { note in
        let error = note.userInfo?[AVCaptureSessionErrorKey] as? AVError
        let shouldRestart = error?.code == .mediaServicesWereReset || !session.isRunning
        continuation.yield(.runtimeError(shouldRestart: shouldRestart))
      },
    ]
  }

  deinit {
    let center = NotificationCenter.default
    for token in tokens { center.removeObserver(token) }
    continuation.finish()
  }
}
