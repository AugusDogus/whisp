import AVFoundation
import Foundation
import ImageIO
import os
import UniformTypeIdentifiers
import WhispCore

/// Compresses captures before encryption (port of `SendCompression.swift`).
/// Writes to `output + ".partial"`, fsyncs, then atomically renames, so a
/// half-written file is never mistaken for a finished one.
enum MediaCompressor {
  static let maxPhotoPixelSize = 1280
  static let photoQuality = 0.82

  enum Failure: Error, LocalizedError, Equatable {
    case unreadableSource
    case encodingFailed
    case exportFailed(String)
    case renameFailed(Int32)

    var errorDescription: String? {
      switch self {
      case .unreadableSource: "The captured media could not be read. The original stays queued."
      case .encodingFailed: "The photo could not be encoded. The original stays queued."
      case .exportFailed(let reason): "The video could not be compressed (\(reason)). The original stays queued."
      case .renameFailed(let code): "The compressed file could not be saved (errno \(code)). The original stays queued."
      }
    }
  }

  static func compress(_ kind: MediaKind, from source: String, to output: String) async throws {
    let partial = URL(fileURLWithPath: output + ".partial")
    let files = FileManager.default
    if files.fileExists(atPath: partial.path) { try files.removeItem(at: partial) }
    do {
      switch kind {
      case .photo: try compressPhoto(source: URL(fileURLWithPath: source), destination: partial)
      case .video: try await compressVideo(source: URL(fileURLWithPath: source), destination: partial)
      }
      try Task.checkCancellation()
      let handle = try FileHandle(forWritingTo: partial)
      try handle.synchronize()
      try handle.close()
      guard rename(partial.path, output) == 0 else { throw Failure.renameFailed(errno) }
    } catch {
      if files.fileExists(atPath: partial.path) {
        do { try files.removeItem(at: partial) } catch {
          Logger.send.error("Removing a partial compression output failed: \(error.localizedDescription, privacy: .public)")
        }
      }
      throw error
    }
  }

  /// ImageIO downsamples before decoding, applies the EXIF orientation, and
  /// writes only pixels: no EXIF, GPS, or maker metadata survives.
  private static func compressPhoto(source: URL, destination: URL) throws {
    guard let imageSource = CGImageSourceCreateWithURL(source as CFURL, nil),
      let image = CGImageSourceCreateThumbnailAtIndex(
        imageSource, 0,
        [
          kCGImageSourceCreateThumbnailFromImageAlways: true,
          kCGImageSourceCreateThumbnailWithTransform: true,
          kCGImageSourceThumbnailMaxPixelSize: maxPhotoPixelSize,
        ] as CFDictionary)
    else { throw Failure.unreadableSource }
    guard
      let jpeg = CGImageDestinationCreateWithURL(destination as CFURL, UTType.jpeg.identifier as CFString, 1, nil)
    else { throw Failure.encodingFailed }
    CGImageDestinationAddImage(
      jpeg, image, [kCGImageDestinationLossyCompressionQuality: photoQuality] as CFDictionary)
    guard CGImageDestinationFinalize(jpeg) else { throw Failure.encodingFailed }
  }

  private static func compressVideo(source: URL, destination: URL) async throws {
    // The core stores the capture as `source` with no extension, and
    // AVFoundation picks a reader by extension. Captures are QuickTime movies.
    let options: [String: Any] = source.pathExtension.isEmpty ? [AVURLAssetOverrideMIMETypeKey: "video/quicktime"] : [:]
    let asset = AVURLAsset(url: source, options: options)
    guard let export = AVAssetExportSession(asset: asset, presetName: AVAssetExportPreset1280x720) else {
      throw Failure.exportFailed("no 720p export for this asset")
    }
    export.shouldOptimizeForNetworkUse = true
    export.metadata = []
    export.metadataItemFilter = .forSharing()
    do {
      try await export.export(to: destination, as: .mp4)
    } catch is CancellationError {
      throw CancellationError()
    } catch {
      throw Failure.exportFailed(error.localizedDescription)
    }
  }
}
