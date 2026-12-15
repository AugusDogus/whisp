import AVFoundation
import Foundation
import ImageIO
import os
import UIKit
import UniformTypeIdentifiers
import WhispCore

/// A photo or video waiting to be sent. Its file lives in a private temporary
/// directory until the core copies it into a send job.
struct Capture: Identifiable, Sendable {
  enum Media: Sendable {
    /// The decoded photo, already oriented for display.
    case photo(UIImage)
    /// A recorded movie; `size` is its display size (track transform applied).
    case video(duration: Duration, size: CGSize)
  }

  let id = UUID()
  let fileURL: URL
  let media: Media

  var kind: MediaKind {
    switch media {
    case .photo: .photo
    case .video: .video
    }
  }

  /// Pixel size as displayed.
  var displaySize: CGSize {
    switch media {
    case .photo(let image): CGSize(width: image.size.width * image.scale, height: image.size.height * image.scale)
    case .video(_, let size): size
    }
  }
}

extension Capture: Equatable {
  static func == (lhs: Capture, rhs: Capture) -> Bool { lhs.id == rhs.id }
}

/// Private, complete-protection storage for captures before they are queued.
enum CaptureStore {
  static var directory: URL {
    URL.temporaryDirectory.appending(path: "whisp-captures", directoryHint: .isDirectory)
  }

  /// A fresh file URL in the capture directory (the directory is created).
  /// Files created there (recordings, captioned exports) inherit its
  /// complete protection, so they are unreadable while the device is locked.
  static func newFile(extension fileExtension: String) throws -> URL {
    let attributes: [FileAttributeKey: Any] = [.protectionKey: FileProtectionType.complete]
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true, attributes: attributes)
    // An existing directory keeps whatever class it was created with.
    try FileManager.default.setAttributes(attributes, ofItemAtPath: directory.path(percentEncoded: false))
    return directory.appending(path: "\(UUID().uuidString).\(fileExtension)")
  }

  static func save(_ data: Data, fileExtension: String) throws -> URL {
    let url = try newFile(extension: fileExtension)
    try data.write(to: url, options: [.atomic, .completeFileProtection])
    return url
  }

  /// The extension for the image format `data` is encoded in (`heic`,
  /// `jpeg`, ...), or nil when it isn't an image.
  static func fileExtension(for data: Data) -> String? {
    guard let source = CGImageSourceCreateWithData(data as CFData, nil),
      let type = CGImageSourceGetType(source)
    else { return nil }
    return UTType(type as String)?.preferredFilenameExtension
  }

  static func remove(_ url: URL) {
    do {
      try FileManager.default.removeItem(at: url)
    } catch CocoaError.fileNoSuchFile {
      return
    } catch {
      Logger.camera.error("Removing a capture failed: \(error.localizedDescription, privacy: .private)")
    }
  }

  /// Removes captures a previous process left behind.
  static func purge() {
    remove(directory)
  }

  /// Keep file I/O and decoding off the camera UI. Only the review is
  /// downsampled. Saving and caption export still read the original file.
  @concurrent static func storePhoto(_ data: Data) async throws -> Capture {
    guard let fileExtension = fileExtension(for: data) else {
      throw CaptureEngineError.captureFailed("unrecognized image format")
    }
    let url = try save(data, fileExtension: fileExtension)
    guard let image = await decodeForDisplay(url) else {
      remove(url)
      throw CaptureEngineError.captureFailed("unreadable image")
    }
    return Capture(fileURL: url, media: .photo(image))
  }

  /// One oriented, decoded image for both display and barcode detection.
  @concurrent static func decodeForDisplay(_ url: URL) async -> UIImage? {
    let options = [
      kCGImageSourceCreateThumbnailFromImageAlways: true,
      kCGImageSourceCreateThumbnailWithTransform: true,
      kCGImageSourceShouldCacheImmediately: true,
      kCGImageSourceThumbnailMaxPixelSize: 2048,
    ] as CFDictionary
    guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
      let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options)
    else { return nil }
    return UIImage(cgImage: image)
  }

  /// Reads a recorded movie's duration and display size.
  static func videoMedia(_ url: URL) async throws -> Capture.Media {
    let asset = AVURLAsset(url: url)
    let duration = try await asset.load(.duration)
    guard let track = try await asset.loadTracks(withMediaType: .video).first else {
      throw CaptureEngineError.captureFailed("the recording has no video")
    }
    let (natural, transform) = try await track.load(.naturalSize, .preferredTransform)
    let rect = CGRect(origin: .zero, size: natural).applying(transform)
    return .video(
      duration: .milliseconds(Int64(duration.seconds * 1000)), size: CGSize(width: abs(rect.width), height: abs(rect.height)))
  }
}
