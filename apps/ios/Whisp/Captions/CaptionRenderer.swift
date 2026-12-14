@preconcurrency import AVFoundation
import CoreImage
import UIKit

/// Draws captions into a capture's pixels before it is sent (the Expo
/// `react-native-media-compositor` step), with Core Graphics for photos and
/// an `AVVideoComposition` for videos (audio is kept).
///
/// Photos are cropped to the review canvas before saving or queuing a send.
/// Video captions are mapped into the visible part of the original frame.
enum CaptionRenderer {
  enum Failure: Error, LocalizedError, Equatable {
    case missingFrame
    case unreadableMedia
    case encodingFailed
    case exportFailed(String)

    var errorDescription: String? {
      switch self {
      case .missingFrame: "The photo frame isn't ready. Wait for the preview and try again."
      case .unreadableMedia: "The capture couldn't be read. Your original is unchanged."
      case .encodingFailed: "The photo couldn't be prepared. Your original is unchanged."
      case .exportFailed(let reason): "The captioned video couldn't be made (\(reason)). Your capture is unchanged."
      }
    }
  }

  @concurrent static func render(_ capture: Capture, captions: [Caption], canvas: CGSize) async throws -> Capture {
    let visible = captions.filter { !$0.isEmpty }
    switch capture.media {
    case .photo:
      guard canvas.width.isFinite, canvas.height.isFinite, canvas.width > 0, canvas.height > 0 else {
        throw Failure.missingFrame
      }
      return try renderPhoto(capture, captions: visible, canvas: canvas)
    case .video:
      guard !visible.isEmpty, canvas.width > 0, canvas.height > 0 else { return capture }
      let url = try CaptureStore.newFile(extension: "mov")
      try await renderVideo(source: capture.fileURL, captions: visible, canvas: canvas, to: url)
      return Capture(fileURL: url, media: try await CaptureStore.videoMedia(url))
    }
  }

  /// The part of `media` (pixels) visible when it aspect-fills `canvas` (points).
  static func visibleRect(media: CGSize, canvas: CGSize) -> CGRect {
    let size = CGSize(
      width: min(media.width, media.height * canvas.width / canvas.height),
      height: min(media.height, media.width * canvas.height / canvas.width))
    return CGRect(
      x: (media.width - size.width) / 2, y: (media.height - size.height) / 2, width: size.width, height: size.height)
  }

  /// The captions alone on a transparent canvas, rendered at `pixelSize`.
  static func overlay(_ captions: [Caption], canvas: CGSize, pixelSize: CGSize) -> UIImage {
    let format = UIGraphicsImageRendererFormat()
    format.scale = pixelSize.width / canvas.width
    format.opaque = false
    return UIGraphicsImageRenderer(size: canvas, format: format).image { context in
      for caption in captions {
        let height = CaptionStyle.barHeight(for: caption.text, width: canvas.width)
        let bar = CGRect(x: 0, y: caption.y * canvas.height, width: canvas.width, height: height)
        UIColor(white: 0, alpha: CaptionStyle.backgroundOpacity).setFill()
        context.fill(bar)
        CaptionStyle.attributed(caption.text).draw(
          with: bar.insetBy(dx: CaptionStyle.horizontalPadding, dy: CaptionStyle.verticalPadding),
          options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil)
      }
    }
  }

  // MARK: Photo

  private static func renderPhoto(_ capture: Capture, captions: [Caption], canvas: CGSize) throws -> Capture {
    guard let image = UIImage(contentsOfFile: capture.fileURL.path(percentEncoded: false)) else { throw Failure.unreadableMedia }
    let pixelSize = CGSize(width: image.size.width * image.scale, height: image.size.height * image.scale)
    if captions.isEmpty, pixelSize.width * canvas.height == pixelSize.height * canvas.width { return capture }
    let visible = visibleRect(media: pixelSize, canvas: canvas)
    // Round toward the center so even a fractional edge cannot add a hidden column or row.
    let x = ceil(visible.minX), y = ceil(visible.minY)
    let size = CGSize(width: pixelSize.width - 2 * x, height: pixelSize.height - 2 * y)
    guard size.width > 0, size.height > 0 else { throw Failure.missingFrame }
    let format = UIGraphicsImageRendererFormat()
    format.scale = 1
    format.opaque = true
    let rendered = UIGraphicsImageRenderer(size: size, format: format).image { _ in
      image.draw(in: CGRect(origin: CGPoint(x: -x, y: -y), size: pixelSize))
      if !captions.isEmpty {
        overlay(captions, canvas: canvas, pixelSize: size).draw(in: CGRect(origin: .zero, size: size))
      }
    }
    guard let data = rendered.jpegData(compressionQuality: 0.95) else { throw Failure.encodingFailed }
    let url = try CaptureStore.save(data, fileExtension: "jpeg")
    return Capture(fileURL: url, media: .photo(rendered))
  }

  // MARK: Video

  private static func renderVideo(source: URL, captions: [Caption], canvas: CGSize, to url: URL) async throws {
    let asset = AVURLAsset(url: source)
    let composition: AVVideoComposition
    do {
      guard let track = try await asset.loadTracks(withMediaType: .video).first else { throw Failure.unreadableMedia }
      let (natural, transform) = try await track.load(.naturalSize, .preferredTransform)
      let display = CGRect(origin: .zero, size: natural).applying(transform).size
      let media = CGSize(width: abs(display.width), height: abs(display.height))
      let visible = visibleRect(media: media, canvas: canvas)
      guard let cgOverlay = overlay(captions, canvas: canvas, pixelSize: visible.size).cgImage else {
        throw Failure.encodingFailed
      }
      // Core Image's origin is bottom-left.
      let placed = CIImage(cgImage: cgOverlay)
        .transformed(by: CGAffineTransform(scaleX: visible.width / CGFloat(cgOverlay.width), y: visible.height / CGFloat(cgOverlay.height)))
        .transformed(by: CGAffineTransform(translationX: visible.minX, y: media.height - visible.maxY))
      let overlayImage = SendableImage(image: placed)
      // Blend in gamma-encoded sRGB, as UIKit and SwiftUI do, so the bar is as
      // dark as in the editor (Core Image's default linear blend is lighter).
      guard let sRGB = CGColorSpace(name: CGColorSpace.sRGB) else { throw Failure.encodingFailed }
      let context = SendableContext(context: CIContext(options: [.workingColorSpace: sRGB]))
      composition = try await AVVideoComposition.videoComposition(with: asset) { request in
        let output = overlayImage.image.composited(over: request.sourceImage)
        request.finish(with: output.cropped(to: request.sourceImage.extent), context: context.context)
      }
    } catch let failure as Failure {
      throw failure
    } catch {
      throw Failure.exportFailed(error.localizedDescription)
    }
    guard let export = AVAssetExportSession(asset: asset, presetName: AVAssetExportPresetHighestQuality) else {
      throw Failure.exportFailed("no export session for this video")
    }
    export.videoComposition = composition
    do {
      try await export.export(to: url, as: .mov)
    } catch {
      throw Failure.exportFailed(error.localizedDescription)
    }
  }
}

/// `CIImage` is immutable; this lets the composition handler capture it.
private struct SendableImage: @unchecked Sendable {
  let image: CIImage
}

/// `CIContext` is thread-safe; it just isn't marked `Sendable`.
private struct SendableContext: @unchecked Sendable {
  let context: CIContext
}
