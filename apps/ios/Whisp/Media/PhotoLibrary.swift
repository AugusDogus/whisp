import Photos
import UIKit

/// Saves captures to the user's photo library (add-only access).
enum PhotoLibrary {
  enum Failure: Error, LocalizedError, Equatable {
    case denied
    case failed(String)

    var errorDescription: String? {
      switch self {
      case .denied: "whisp can't add to your photo library. Allow \"Add Photos Only\" for whisp in Settings."
      case .failed(let reason): "The capture couldn't be saved to Photos (\(reason)). It's still here to send."
      }
    }
  }

  static func save(_ capture: Capture) async throws {
    let status = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
    guard status == .authorized || status == .limited else { throw Failure.denied }
    let url = capture.fileURL
    let kind = capture.kind
    do {
      try await PHPhotoLibrary.shared().performChanges {
        let request = PHAssetCreationRequest.forAsset()
        request.addResource(with: kind == .video ? .video : .photo, fileURL: url, options: nil)
      }
    } catch {
      throw Failure.failed(error.localizedDescription)
    }
  }
}
