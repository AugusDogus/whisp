@preconcurrency import AVFoundation
import Observation
import os
import UIKit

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
  private(set) var position: CameraPosition = .back
  private(set) var hasFlash = false
  var flash: FlashMode = .off
  private(set) var isCapturing = false
  private(set) var capture: Capture?
  /// Increments on every shutter press, for haptics and the shutter flash.
  private(set) var shutterCount = 0

  init(source: Source) {
    self.source = source
  }

  static func live() -> CameraModel {
    CameraModel(source: .live(CaptureEngine()))
  }

  var engine: CaptureEngine? {
    if case .live(let engine) = source { engine } else { nil }
  }

  func start() async {
    guard status != .running, status != .starting else { return }
    guard case .live(let engine) = source else {
      status = .running
      hasFlash = true
      return
    }
    guard CaptureEngine.hasCamera else {
      status = .unavailable
      return
    }
    status = .starting
    guard await Self.requestAccess() else {
      status = .denied
      return
    }
    do {
      hasFlash = try await engine.start(position: position)
      status = .running
    } catch {
      Logger.camera.error("Starting the camera failed: \(error.localizedDescription, privacy: .public)")
      status = .failed(Problem(kind: .failure, title: "Camera unavailable", message: error.localizedDescription))
    }
  }

  func stop() async {
    guard case .live(let engine) = source, status == .running else { return }
    status = .idle
    await engine.stop()
  }

  func flip() async {
    let next = position.flipped
    guard case .live(let engine) = source else {
      position = next
      return
    }
    do {
      hasFlash = try await engine.switchTo(next)
      position = next
    } catch {
      Logger.camera.error("Switching cameras failed: \(error.localizedDescription, privacy: .public)")
    }
  }

  func shoot() async throws {
    guard !isCapturing, capture == nil, status == .running else { return }
    isCapturing = true
    shutterCount += 1
    defer { isCapturing = false }
    let data: Data
    switch source {
    case .live(let engine):
      data = try await engine.capture(flash: flash)
    case .sample:
      guard let sample = SampleArtwork.photo(seed: shutterCount) else {
        throw CaptureEngineError.captureFailed("sample rendering failed")
      }
      data = sample
    }
    // The camera encodes HEIC on most devices and JPEG elsewhere.
    guard let fileExtension = CaptureStore.fileExtension(for: data) else {
      throw CaptureEngineError.captureFailed("unrecognized image format")
    }
    let url = try CaptureStore.save(data, fileExtension: fileExtension)
    guard let image = await CaptureStore.decodeForDisplay(url) else {
      CaptureStore.remove(url)
      throw CaptureEngineError.captureFailed("unreadable image")
    }
    capture = Capture(fileURL: url, image: image, kind: .photo)
  }

  /// Drops the capture and deletes its file.
  func discard() {
    guard let capture else { return }
    self.capture = nil
    CaptureStore.remove(capture.fileURL)
  }

  /// Shows a capture without taking one (previews and snapshots).
  func present(_ capture: Capture) {
    self.capture = capture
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
