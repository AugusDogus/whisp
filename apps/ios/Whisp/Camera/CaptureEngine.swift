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

/// Owns the `AVCaptureSession`. Every session mutation and the blocking
/// `startRunning`/`stopRunning` calls run on the actor's private serial queue,
/// never the main thread.
actor CaptureEngine {
  private nonisolated let queue = DispatchSerialQueue(label: "whisp.chat.camera", qos: .userInitiated)
  nonisolated var unownedExecutor: UnownedSerialExecutor { queue.asUnownedSerialExecutor() }

  /// Handed to the preview layer on the main thread, which AVFoundation supports.
  nonisolated let session = AVCaptureSession()
  private let photoOutput = AVCapturePhotoOutput()
  private let movieOutput = AVCaptureMovieFileOutput()
  private var input: AVCaptureDeviceInput?
  private var audioInput: AVCaptureDeviceInput?
  private var isConfigured = false
  private var inFlight: PhotoCaptureDelegate?
  private var recording: MovieRecordingDelegate?

  /// Longest video a hold on the shutter records.
  static let maxRecordingDuration = CMTime(seconds: 60, preferredTimescale: 600)

  static var hasCamera: Bool {
    AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .unspecified) != nil
  }

  /// Configures on first use, then starts the session. Returns whether the
  /// active camera has a flash.
  func start(position: CameraPosition) throws -> Bool {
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
      photoOutput.maxPhotoQualityPrioritization = .balanced
      // The microphone is attached only while recording (AppAudioSession),
      // so the preview neither shows the mic indicator nor stops music.
      session.automaticallyConfiguresApplicationAudioSession = false
      isConfigured = true
    }
    if !session.isRunning { session.startRunning() }
    return input?.device.hasFlash ?? false
  }

  func stop() {
    if movieOutput.isRecording { movieOutput.stopRecording() }
    if session.isRunning { session.stopRunning() }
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
    let delegate = MovieRecordingDelegate(continuation)
    recording = delegate
    movieOutput.startRecording(to: url, recordingDelegate: delegate)
    return Task {
      defer { finishRecording() }
      for try await url in stream { return url }
      throw CaptureEngineError.recordingFailed("no file")
    }
  }

  func stopRecording() {
    if movieOutput.isRecording { movieOutput.stopRecording() }
  }

  private func finishRecording() {
    recording = nil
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
      Logger.camera.notice("Torch unavailable: \(error.localizedDescription, privacy: .public)")
    }
  }

  /// Zoom factor clamped to what the active camera supports.
  func zoom(to factor: CGFloat) {
    guard let device = input?.device else { return }
    let clamped = min(max(factor, device.minAvailableVideoZoomFactor), min(device.maxAvailableVideoZoomFactor, CameraModel.maxZoom))
    do {
      try device.lockForConfiguration()
      device.videoZoomFactor = clamped
      device.unlockForConfiguration()
    } catch {
      Logger.camera.notice("Zoom unavailable: \(error.localizedDescription, privacy: .public)")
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
      Logger.camera.notice("Focus unavailable: \(error.localizedDescription, privacy: .public)")
    }
  }

  /// Switches cameras and returns whether the new one has a flash.
  func switchTo(_ position: CameraPosition) throws -> Bool {
    session.beginConfiguration()
    defer { session.commitConfiguration() }
    try attachInput(position)
    return input?.device.hasFlash ?? false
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

  private func attachInput(_ position: CameraPosition) throws {
    guard
      let device = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: position.device)
    else { throw CaptureEngineError.noCamera }
    let newInput = try AVCaptureDeviceInput(device: device)
    if let input { session.removeInput(input) }
    guard session.canAddInput(newInput) else {
      if let input { session.addInput(input) }
      throw CaptureEngineError.cannotAddInput
    }
    session.addInput(newInput)
    input = newInput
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

  init(_ continuation: AsyncThrowingStream<URL, any Error>.Continuation) {
    self.continuation = continuation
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
