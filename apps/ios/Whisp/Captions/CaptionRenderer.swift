@preconcurrency import AVFoundation
import CoreImage
import ImageIO
import UIKit
import UniformTypeIdentifiers

/// Draws captions into a capture's pixels before it is sent (the Expo
/// `react-native-media-compositor` step), with Core Graphics for photos and
/// an `AVVideoComposition` for videos (audio is kept).
///
/// The editor shows media aspect-filled in a canvas, so captions are mapped
/// into the part of the media that was visible: what you saw is what is sent.
enum CaptionRenderer {
  enum Failure: Error, LocalizedError, Equatable {
    case unreadableMedia
    case encodingFailed
    case exportFailed(String)

    var errorDescription: String? {
      switch self {
      case .unreadableMedia: "The captured media couldn't be read to add captions. Your capture is unchanged."
      case .encodingFailed: "The captioned photo couldn't be saved. Your capture is unchanged."
      case .exportFailed(let reason): "The captioned video couldn't be made (\(reason)). Your capture is unchanged."
      }
    }
  }

  /// Returns `capture` with `captions` drawn in, as a new file. Returns the
  /// capture unchanged when there is nothing to draw.
  static func render(_ capture: Capture, captions: [Caption], canvas: CGSize) async throws -> Capture {
    let visible = captions.filter { !$0.isEmpty }
    guard !visible.isEmpty, canvas.width > 0, canvas.height > 0 else { return capture }
    switch capture.media {
    case .photo:
      let url = try CaptureStore.newFile(extension: "jpeg")
      let image = try renderPhoto(source: capture.fileURL, captions: visible, canvas: canvas, to: url)
      return Capture(fileURL: url, media: .photo(image))
    case .video:
      let url = try CaptureStore.newFile(extension: "mov")
      try await renderVideo(source: capture.fileURL, captions: visible, canvas: canvas, to: url)
      return Capture(fileURL: url, media: try await CaptureStore.videoMedia(url))
    }
  }

  /// The part of `media` (pixels) visible when it aspect-fills `canvas` (points).
  static func visibleRect(media: CGSize, canvas: CGSize) -> CGRect {
    let scale = max(canvas.width / media.width, canvas.height / media.height)
    let size = CGSize(width: canvas.width / scale, height: canvas.height / scale)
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

  private static func renderPhoto(source: URL, captions: [Caption], canvas: CGSize, to url: URL) throws -> UIImage {
    guard let image = UIImage(contentsOfFile: source.path(percentEncoded: false)) else { throw Failure.unreadableMedia }
    let pixelSize = CGSize(width: image.size.width * image.scale, height: image.size.height * image.scale)
    let visible = visibleRect(media: pixelSize, canvas: canvas)
    let overlay = overlay(captions, canvas: canvas, pixelSize: visible.size)
    let format = UIGraphicsImageRendererFormat()
    format.scale = 1
    format.opaque = true
    let rendered = UIGraphicsImageRenderer(size: pixelSize, format: format).image { _ in
      image.draw(in: CGRect(origin: .zero, size: pixelSize))
      overlay.draw(in: visible)
    }
    guard let cgImage = rendered.cgImage,
      let destination = CGImageDestinationCreateWithURL(url as CFURL, UTType.jpeg.identifier as CFString, 1, nil)
    else { throw Failure.encodingFailed }
    CGImageDestinationAddImage(destination, cgImage, [kCGImageDestinationLossyCompressionQuality: 0.95] as CFDictionary)
    guard CGImageDestinationFinalize(destination) else { throw Failure.encodingFailed }
    return rendered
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
