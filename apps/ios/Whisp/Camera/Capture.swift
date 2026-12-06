import Foundation
import ImageIO
import os
import UIKit
import UniformTypeIdentifiers
import WhispCore

/// A photo waiting to be sent. Its file lives in a private temporary
/// directory until the core copies it into a send job.
struct Capture: Identifiable, Sendable {
  let id = UUID()
  let fileURL: URL
  let image: UIImage
  let kind: MediaKind
}

extension Capture: Equatable {
  static func == (lhs: Capture, rhs: Capture) -> Bool { lhs.id == rhs.id }
}

/// Private, complete-protection storage for captures before they are queued.
enum CaptureStore {
  static var directory: URL {
    URL.temporaryDirectory.appending(path: "whisp-captures", directoryHint: .isDirectory)
  }

  static func save(_ data: Data, fileExtension: String) throws -> URL {
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    let url = directory.appending(path: "\(UUID().uuidString).\(fileExtension)")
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
      Logger.camera.error("Removing a capture failed: \(error.localizedDescription, privacy: .public)")
    }
  }

  /// Removes captures a previous process left behind.
  static func purge() {
    remove(directory)
  }

  /// Decodes and pre-renders an image off the main thread.
  static func decodeForDisplay(_ url: URL) async -> UIImage? {
    guard let image = UIImage(contentsOfFile: url.path(percentEncoded: false)) else { return nil }
    return await image.byPreparingForDisplay() ?? image
  }
}
