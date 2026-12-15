import AVFoundation
import CryptoKit
import Foundation
import ImageIO
import os
import Synchronization
import UniformTypeIdentifiers
import WhispCore

/// Compresses captures before encryption (port of `SendCompression.swift`).
/// Writes to `output + ".partial"`, fsyncs, then atomically renames, so a
/// half-written file is never mistaken for a finished one.
enum MediaCompressor {
  static let maxPhotoPixelSize = 1280
  /// The frame `videoExport` fits a send into, in either orientation.
  static let maxVideoSize = CGSize(width: 1280, height: 720)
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
      let sourceURL = URL(fileURLWithPath: source)
      if SendArtifacts.shared.contains(sourceURL, kind: kind) {
        // Already exported at the send format by this process (see
        // `SendArtifacts`): copying keeps the exact bytes instead of decoding
        // and encoding the same media a second time.
        try files.copyItem(at: sourceURL, to: partial)
      } else {
        switch kind {
        case .photo: try compressPhoto(source: sourceURL, destination: partial)
        case .video: try await compressVideo(source: sourceURL, destination: partial)
        }
      }
      try Task.checkCancellation()
      let handle = try FileHandle(forWritingTo: partial)
      try handle.synchronize()
      try handle.close()
      guard rename(partial.path, output) == 0 else { throw Failure.renameFailed(errno) }
    } catch {
      if files.fileExists(atPath: partial.path) {
        do { try files.removeItem(at: partial) } catch {
          Logger.send.error("Removing a partial compression output failed: \(error.localizedDescription, privacy: .private)")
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
    try writeJPEG(image, to: destination)
  }

  /// The send JPEG encoding: pixels only, at `photoQuality`.
  static func writeJPEG(_ image: CGImage, to destination: URL) throws {
    guard
      let jpeg = CGImageDestinationCreateWithURL(destination as CFURL, UTType.jpeg.identifier as CFString, 1, nil)
    else { throw Failure.encodingFailed }
    CGImageDestinationAddImage(
      jpeg, image, [kCGImageDestinationLossyCompressionQuality: photoQuality] as CFDictionary)
    guard CGImageDestinationFinalize(jpeg) else { throw Failure.encodingFailed }
  }

  /// The send video export: at most 720p, network-optimized MP4, no metadata.
  static func videoExport(_ asset: AVAsset) -> AVAssetExportSession? {
    guard let export = AVAssetExportSession(asset: asset, presetName: AVAssetExportPreset1280x720) else { return nil }
    export.shouldOptimizeForNetworkUse = true
    export.metadata = []
    export.metadataItemFilter = .forSharing()
    return export
  }

  private static func compressVideo(source: URL, destination: URL) async throws {
    // The core stores the capture as `source` with no extension, and
    // AVFoundation picks a reader by extension. Captures are QuickTime movies.
    let options: [String: Any] = source.pathExtension.isEmpty ? [AVURLAssetOverrideMIMETypeKey: "video/quicktime"] : [:]
    let asset = AVURLAsset(url: source, options: options)
    guard let export = videoExport(asset) else {
      throw Failure.exportFailed("no 720p export for this asset")
    }
    do {
      try await export.export(to: destination, as: .mp4)
    } catch is CancellationError {
      throw CancellationError()
    } catch {
      throw Failure.exportFailed(error.localizedDescription)
    }
  }
}

/// Send exports this process rendered directly in the compressed send format
/// (`CaptionRenderer` with `.send`), identified by SHA-256 of their bytes. The
/// core copies a queued file verbatim, so the compressor recognizes it and
/// skips a second, lossy encode. Anything else (raw captures, jobs queued by
/// an earlier launch or app version) is compressed as before. Holds digests
/// only, never media, and forgets them on relaunch.
final class SendArtifacts: Sendable {
  static let shared = SendArtifacts()
  private static let limit = 16
  private let digests = Mutex<[(digest: SHA256.Digest, kind: MediaKind)]>([])

  func register(_ url: URL, kind: MediaKind) {
    guard let digest = Self.digest(url) else { return }
    digests.withLock { entries in
      entries.append((digest, kind))
      if entries.count > Self.limit { entries.removeFirst(entries.count - Self.limit) }
    }
  }

  func contains(_ url: URL, kind: MediaKind) -> Bool {
    guard digests.withLock({ !$0.isEmpty }), let digest = Self.digest(url) else { return false }
    return digests.withLock { $0.contains { $0.digest == digest && $0.kind == kind } }
  }

  private static func digest(_ url: URL) -> SHA256.Digest? {
    guard let handle = try? FileHandle(forReadingFrom: url) else { return nil }
    defer { try? handle.close() }
    var hasher = SHA256()
    do {
      // `read(upToCount:)` answers nil or empty data at the end of the file.
      while let chunk = try handle.read(upToCount: 1 << 20), !chunk.isEmpty {
        hasher.update(data: chunk)
      }
    } catch {
      return nil
    }
    return hasher.finalize()
  }
}
