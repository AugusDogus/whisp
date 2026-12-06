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

  var errorDescription: String? {
    switch self {
    case .noCamera: "This device has no camera whisp can use."
    case .cannotAddInput: "The camera is in use by something else. Close other camera apps and try again."
    case .cannotAddOutput: "The camera couldn't be set up for photos."
    case .captureFailed(let reason): "The photo couldn't be taken (\(reason)). Try again."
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
  private var input: AVCaptureDeviceInput?
  private var isConfigured = false
  private var inFlight: PhotoCaptureDelegate?

  static var hasCamera: Bool {
    AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .unspecified) != nil
  }

  /// Configures on first use, then starts the session. Returns whether the
  /// active camera has a flash.
  func start(position: CameraPosition) throws -> Bool {
    if !isConfigured {
      session.beginConfiguration()
      defer { session.commitConfiguration() }
      session.sessionPreset = .photo
      try attachInput(position)
      guard session.canAddOutput(photoOutput) else { throw CaptureEngineError.cannotAddOutput }
      session.addOutput(photoOutput)
      photoOutput.maxPhotoQualityPrioritization = .balanced
      isConfigured = true
    }
    if !session.isRunning { session.startRunning() }
    return input?.device.hasFlash ?? false
  }

  func stop() {
    if session.isRunning { session.stopRunning() }
  }

  /// Switches cameras and returns whether the new one has a flash.
  func switchTo(_ position: CameraPosition) throws -> Bool {
    session.beginConfiguration()
    defer { session.commitConfiguration() }
    try attachInput(position)
    return input?.device.hasFlash ?? false
  }

  /// Captures a portrait photo and returns its encoded data: HEIC where the
  /// device supports it (the `AVCapturePhotoSettings()` default), else JPEG.
  func capture(flash: FlashMode) async throws -> Data {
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
      if connection.isVideoRotationAngleSupported(90) { connection.videoRotationAngle = 90 }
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
