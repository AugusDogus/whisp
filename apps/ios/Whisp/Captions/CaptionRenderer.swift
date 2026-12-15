@preconcurrency import AVFoundation
import CoreImage
import ImageIO
import UIKit

/// Frozen when the recipient picker opens, so its thumbnail and eventual send
/// keep the exact same crop and edits even if the window resizes.
struct CaptureEdits: Sendable {
  let canvas: CGSize
  let captions: [Caption]
  let markup: [Markup]

  func render(_ capture: Capture, for target: ExportTarget) async throws -> Capture {
    try await CaptionRenderer.render(capture, captions: captions, canvas: canvas, markup: markup, for: target)
  }

  /// Render directly at thumbnail resolution, including a video's first frame.
  /// The raw camera frame must never flash underneath a drawing in the picker.
  @concurrent func thumbnail(_ image: UIImage) async -> UIImage? {
    guard canvas.width.isFinite, canvas.height.isFinite, canvas.width > 0, canvas.height > 0,
      image.size.width > 0, image.size.height > 0 else { return nil }
    let format = UIGraphicsImageRendererFormat()
    format.scale = 240 / max(canvas.width, canvas.height)
    format.opaque = true
    let scale = max(canvas.width / image.size.width, canvas.height / image.size.height)
    let size = CGSize(width: image.size.width * scale, height: image.size.height * scale)
    return UIGraphicsImageRenderer(size: canvas, format: format).image { _ in
      image.draw(in: CGRect(
        x: (canvas.width - size.width) / 2, y: (canvas.height - size.height) / 2,
        width: size.width, height: size.height))
      if !captions.isEmpty || !markup.isEmpty {
        let pixels = CGSize(width: canvas.width * format.scale, height: canvas.height * format.scale)
        CaptionRenderer.overlay(captions, canvas: canvas, pixelSize: pixels, markup: markup)
          .draw(in: CGRect(origin: .zero, size: canvas))
      }
    }
  }
}

/// What an export is for. Library saves keep the capture's resolution. Sends
/// render straight into the compressed send format (`MediaCompressor`), so the
/// capture is decoded and encoded once and the queued file needs no second,
/// lossy pass.
enum ExportTarget: Sendable {
  case library
  case send
}

/// Draws markup and captions into a capture's pixels before it is sent (the Expo
/// `react-native-media-compositor` step), with Core Graphics for photos and
/// an `AVVideoComposition` for videos (audio is kept).
///
/// Crop to the review canvas before saving or queuing a send, even without captions.
enum CaptionRenderer {
  enum Failure: Error, LocalizedError, Equatable {
    case missingFrame
    case unreadableMedia
    case encodingFailed
    case exportFailed(String)

    var errorDescription: String? {
      switch self {
      case .missingFrame: "The frame isn't ready. Wait for the preview and try again."
      case .unreadableMedia: "The capture couldn't be read. Your original is unchanged."
      case .encodingFailed: "The capture couldn't be prepared. Your original is unchanged."
      case .exportFailed(let reason): "The video couldn't be prepared (\(reason)). Your capture is unchanged."
      }
    }
  }

  @concurrent static func render(
    _ capture: Capture, captions: [Caption], canvas: CGSize, markup: [Markup] = [], for target: ExportTarget = .library
  ) async throws -> Capture {
    let visible = captions.filter { !$0.isEmpty }
    guard canvas.width.isFinite, canvas.height.isFinite, canvas.width > 0, canvas.height > 0 else {
      throw Failure.missingFrame
    }
    switch capture.media {
    case .photo:
      return try await renderPhoto(capture, captions: visible, canvas: canvas, markup: markup, target: target)
    case .video(_, let display):
      guard display.width > 0, display.height > 0 else { throw Failure.unreadableMedia }
      if visible.isEmpty, markup.isEmpty, display.width * canvas.height == display.height * canvas.width { return capture }
      let rect = visibleRect(media: display, canvas: canvas)
      // A send composites straight at its final size (`maxVideoSize`), so the
      // export never scales the frame again. Video encoders need even
      // dimensions: round inward on both axes.
      let scale = target == .send ? min(1, fitScale(rect.size, within: MediaCompressor.maxVideoSize)) : 1
      let size = CGSize(width: floor(rect.width * scale / 2) * 2, height: floor(rect.height * scale / 2) * 2)
      guard size.width > 0, size.height > 0 else { throw Failure.missingFrame }
      let url = try CaptureStore.newFile(extension: target == .send ? "mp4" : "mov")
      do {
        try await renderVideo(
          source: capture.fileURL, size: size, captions: visible, canvas: canvas, markup: markup, target: target, to: url)
        if target == .send { SendArtifacts.shared.register(url, kind: .video) }
        return Capture(fileURL: url, media: try await CaptureStore.videoMedia(url))
      } catch {
        CaptureStore.remove(url)
        throw error
      }
    }
  }

  /// The largest scale at which `size` fits `bounds` in either orientation.
  static func fitScale(_ size: CGSize, within bounds: CGSize) -> CGFloat {
    min(min(bounds.width, bounds.height) / min(size.width, size.height),
      max(bounds.width, bounds.height) / max(size.width, size.height))
  }

  /// The part of `media` (pixels) visible when it aspect-fills `canvas` (points).
  static func visibleRect(media: CGSize, canvas: CGSize) -> CGRect {
    let size = CGSize(
      width: min(media.width, media.height * canvas.width / canvas.height),
      height: min(media.height, media.width * canvas.height / canvas.width))
    return CGRect(
      x: (media.width - size.width) / 2, y: (media.height - size.height) / 2, width: size.width, height: size.height)
  }

  /// All the edits on a transparent canvas, rendered at `pixelSize`. With
  /// `region` (canvas points), only that part of the canvas is rendered.
  static func overlay(
    _ captions: [Caption], canvas: CGSize, pixelSize: CGSize, markup: [Markup], region: CGRect? = nil
  ) -> UIImage {
    let format = UIGraphicsImageRendererFormat()
    format.scale = pixelSize.width / canvas.width
    format.opaque = false
    let area = region ?? CGRect(origin: .zero, size: canvas)
    return UIGraphicsImageRenderer(size: area.size, format: format).image { context in
      context.cgContext.translateBy(x: -area.minX, y: -area.minY)
      for item in markup { item.draw(in: context.cgContext, canvas: canvas) }
      for caption in captions where !caption.isEmpty {
        let bar = caption.bar(in: canvas)
        UIColor(white: 0, alpha: CaptionStyle.backgroundOpacity).setFill()
        context.cgContext.fill(bar)
        CaptionStyle.attributed(caption.text).draw(
          with: bar.insetBy(dx: CaptionStyle.horizontalPadding, dy: CaptionStyle.verticalPadding),
          options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil)
      }
    }
  }

  // MARK: Photo

  private static func renderPhoto(
    _ capture: Capture, captions: [Caption], canvas: CGSize, markup: [Markup], target: ExportTarget
  ) async throws -> Capture {
    guard var image = UIImage(contentsOfFile: capture.fileURL.path(percentEncoded: false)) else { throw Failure.unreadableMedia }
    var pixelSize = CGSize(width: image.size.width * image.scale, height: image.size.height * image.scale)
    if captions.isEmpty, markup.isEmpty, pixelSize.width * canvas.height == pixelSize.height * canvas.width { return capture }
    if target == .send, let reduced = sendSizedPhoto(capture.fileURL, pixelSize: pixelSize, canvas: canvas) {
      // Decode only the pixels the send keeps: the visible crop at most
      // `maxPhotoPixelSize` on its long edge (an animated photo's movie is
      // smaller still).
      image = reduced
      pixelSize = CGSize(width: reduced.size.width * reduced.scale, height: reduced.size.height * reduced.scale)
    }
    let visible = visibleRect(media: pixelSize, canvas: canvas)
    // Round toward the center so even a fractional edge cannot add a hidden column or row.
    let x = ceil(visible.minX), y = ceil(visible.minY)
    let crop = CGSize(width: pixelSize.width - 2 * x, height: pixelSize.height - 2 * y)
    guard crop.width > 0, crop.height > 0 else { throw Failure.missingFrame }
    #if DEBUG
      if markup.contains(where: { if case .stamp(let stamp) = $0 { return stamp.duration > 0 }; return false }) {
        return try await MotionOverlay.movie(
          photo: image, visible: CGRect(origin: CGPoint(x: x, y: y), size: crop),
          captions: captions, canvas: canvas, markup: markup, target: target)
      }
    #endif
    // A send never exceeds `maxPhotoPixelSize`, even when the reduced decode
    // rounds up or is unavailable: it is registered as final and sent as is.
    let limit = target == .send ? CGFloat(MediaCompressor.maxPhotoPixelSize) / max(crop.width, crop.height) : 1
    let size = limit < 1 ? CGSize(width: floor(crop.width * limit), height: floor(crop.height * limit)) : crop
    guard size.width > 0, size.height > 0 else { throw Failure.missingFrame }
    let sx = size.width / crop.width, sy = size.height / crop.height
    let format = UIGraphicsImageRendererFormat()
    format.scale = 1
    format.opaque = true
    let rendered = UIGraphicsImageRenderer(size: size, format: format).image { _ in
      image.draw(in: CGRect(x: -x * sx, y: -y * sy, width: pixelSize.width * sx, height: pixelSize.height * sy))
      if !captions.isEmpty || !markup.isEmpty {
        overlay(captions, canvas: canvas, pixelSize: size, markup: markup).draw(in: CGRect(origin: .zero, size: size))
      }
    }
    if target == .send {
      guard let cg = rendered.cgImage else { throw Failure.encodingFailed }
      let url = try CaptureStore.newFile(extension: "jpeg")
      do {
        try MediaCompressor.writeJPEG(cg, to: url)
        try (url as NSURL).setResourceValue(URLFileProtection.complete, forKey: .fileProtectionKey)
      } catch {
        CaptureStore.remove(url)
        throw Failure.encodingFailed
      }
      SendArtifacts.shared.register(url, kind: .photo)
      return Capture(fileURL: url, media: .photo(rendered))
    }
    guard let data = rendered.jpegData(compressionQuality: 0.95) else { throw Failure.encodingFailed }
    let url = try CaptureStore.save(data, fileExtension: "jpeg")
    return Capture(fileURL: url, media: .photo(rendered))
  }

  /// The capture decoded upright at the scale where its visible crop's long
  /// edge is at most `MediaCompressor.maxPhotoPixelSize`, or nil when the crop
  /// is already that small (the full decode is then the send size).
  private static func sendSizedPhoto(_ url: URL, pixelSize: CGSize, canvas: CGSize) -> UIImage? {
    let crop = visibleRect(media: pixelSize, canvas: canvas)
    let scale = CGFloat(MediaCompressor.maxPhotoPixelSize) / max(crop.width, crop.height)
    guard scale < 1 else { return nil }
    let longest = ceil(max(pixelSize.width, pixelSize.height) * scale)
    guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
      let image = CGImageSourceCreateThumbnailAtIndex(
        source, 0,
        [
          kCGImageSourceCreateThumbnailFromImageAlways: true,
          kCGImageSourceCreateThumbnailWithTransform: true,
          kCGImageSourceThumbnailMaxPixelSize: longest,
        ] as CFDictionary)
    else { return nil }
    return UIImage(cgImage: image)
  }

  // MARK: Video

  private static func renderVideo(
    source: URL, size: CGSize, captions: [Caption], canvas: CGSize, markup: [Markup], target: ExportTarget, to url: URL
  ) async throws {
    let asset = AVURLAsset(url: source)
    let composition: AVVideoComposition
    do {
      #if DEBUG
        let overlay = try MotionOverlay(captions: captions, canvas: canvas, size: size, markup: markup)
      #else
        let bands: SendableImage?
        if captions.isEmpty && markup.isEmpty {
          bands = nil
        } else {
          guard let image = overlay(captions, canvas: canvas, pixelSize: size, markup: markup).cgImage else {
            throw Failure.encodingFailed
          }
          bands = SendableImage(image: CIImage(cgImage: image).transformed(
            by: CGAffineTransform(scaleX: size.width / CGFloat(image.width), y: size.height / CGFloat(image.height))))
        }
      #endif
      guard let context = SendableContext.sRGB else { throw Failure.encodingFailed }
      // Core Image supplies upright frames. Scale the visible part to `size`
      // and move its center to the output's. Edge pixels repeat outward, so
      // resampling at a frame edge never blends in transparent black.
      let filtered = try await AVMutableVideoComposition.videoComposition(with: asset) { request in
        let source = request.sourceImage
        let visible = visibleRect(media: source.extent.size, canvas: canvas)
        // A library save keeps the capture's pixels unscaled.
        let scale = target == .send ? max(size.width / visible.width, size.height / visible.height) : 1
        let scaled = source.extent.applying(CGAffineTransform(scaleX: scale, y: scale))
        let transform = CGAffineTransform(scaleX: scale, y: scale).concatenating(
          CGAffineTransform(translationX: size.width / 2 - scaled.midX, y: size.height / 2 - scaled.midY))
        let frame = source.clampedToExtent().transformed(by: transform).cropped(to: CGRect(origin: .zero, size: size))
        #if DEBUG
          let result = overlay.composite(over: frame, at: request.compositionTime.seconds)
        #else
          let result = bands?.image.composited(over: frame) ?? frame
        #endif
        request.finish(with: result, context: context.context)
      }
      filtered.renderSize = size
      composition = filtered
    } catch let failure as Failure {
      throw failure
    } catch {
      throw Failure.exportFailed(error.localizedDescription)
    }
    // A send exports once, straight to the compressed send format.
    let session =
      target == .send
      ? MediaCompressor.videoExport(asset)
      : AVAssetExportSession(asset: asset, presetName: AVAssetExportPresetHighestQuality)
    guard let export = session else {
      throw Failure.exportFailed("no export session for this video")
    }
    export.videoComposition = composition
    do {
      try await export.export(to: url, as: target == .send ? .mp4 : .mov)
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
struct SendableContext: @unchecked Sendable {
  let context: CIContext

  /// Blends in gamma-encoded sRGB, as UIKit and SwiftUI do, so the bar is as
  /// dark as in the editor (Core Image's default linear blend is lighter).
  /// Created once: a context owns caches and GPU resources that every export reuses.
  static let sRGB: SendableContext? = CGColorSpace(name: CGColorSpace.sRGB).map {
    SendableContext(context: CIContext(options: [.workingColorSpace: $0]))
  }
}
