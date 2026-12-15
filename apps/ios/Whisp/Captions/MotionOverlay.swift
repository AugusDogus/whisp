#if DEBUG
  @preconcurrency import AVFoundation
  import CoreImage
  import Synchronization
  import UIKit

  /// Keep static runs in the original stacking order. Only the small sticker
  /// images change per frame, even when a drawing or text overlaps an emote.
  /// Each static run is rendered over only the pixels it covers, so stickers
  /// interleaved with drawings never hold a full-frame bitmap per run.
  struct MotionOverlay: Sendable {
    /// The sticker's placed image for its current frame. AVFoundation may ask for
    /// several composition frames at once, so the last frame and its image are
    /// one value behind one lock, held only to read or replace it.
    private final class AnimatedCache: Sendable {
      private struct Placed: @unchecked Sendable {
        // UIImage and CIImage are immutable; only the pair changes, under `last`.
        let frame: UIImage
        let image: CIImage
      }

      let emote: Emote
      let rect: CGRect
      private let last = Mutex<Placed?>(nil)

      init(emote: Emote, rect: CGRect) {
        self.emote = emote
        self.rect = rect
      }

      func image(at time: TimeInterval) -> CIImage? {
        let frame = emote.frame(at: time)
        if let cached = last.withLock({ $0?.frame === frame ? $0?.image : nil }) { return cached }
        guard let cg = frame.cgImage else { return nil }
        let transform = CGAffineTransform(translationX: rect.minX, y: rect.minY)
          .scaledBy(x: rect.width / CGFloat(cg.width), y: rect.height / CGFloat(cg.height))
        let ci = CIImage(cgImage: cg).transformed(by: transform)
        last.withLock { $0 = Placed(frame: frame, image: ci) }
        return ci
      }
    }

    private enum Layer: Sendable {
      case still(CIImage)
      case animated(AnimatedCache)
    }

    private let layers: [Layer]
    let duration: Double

    init(captions: [Caption], canvas: CGSize, size: CGSize, markup: [Markup]) throws {
      var result: [Layer] = []
      var pending: [Markup] = []
      var longest: Double = 0
      let sx = size.width / canvas.width, sy = size.height / canvas.height
      func flush(_ bands: [Caption]) throws {
        guard !pending.isEmpty || !bands.isEmpty else { return }
        defer { pending.removeAll() }
        // The run's bounds on whole output pixels, so the layer is not resampled.
        let covered = (pending.map { $0.bounds(in: canvas) } + bands.map { $0.bar(in: canvas) })
          .reduce(CGRect.null) { $0.union($1) }
        let pixels = CGRect(x: covered.minX * sx, y: covered.minY * sy, width: covered.width * sx, height: covered.height * sy)
          .integral.intersection(CGRect(origin: .zero, size: size))
        guard !pixels.isEmpty else { return }
        let region = CGRect(
          x: pixels.minX / sx, y: pixels.minY / sy, width: pixels.width / sx, height: pixels.height / sy)
        guard
          let image = CaptionRenderer.overlay(bands, canvas: canvas, pixelSize: size, markup: pending, region: region)
            .cgImage
        else { throw CaptionRenderer.Failure.encodingFailed }
        // Core Image's origin is the bottom left.
        let place = CGAffineTransform(scaleX: pixels.width / CGFloat(image.width), y: pixels.height / CGFloat(image.height))
          .concatenating(CGAffineTransform(translationX: pixels.minX, y: size.height - pixels.maxY))
        result.append(.still(CIImage(cgImage: image).transformed(by: place)))
      }
      for item in markup {
        guard case .stamp(let stamp) = item, case .sticker(let emote) = stamp.content, emote.animated else {
          pending.append(item)
          continue
        }
        try flush([])
        longest = max(longest, emote.duration)
        let rect = stamp.frame(in: canvas)
        let dst = CGRect(
          x: rect.minX * sx, y: size.height - rect.maxY * sy, width: rect.width * sx, height: rect.height * sy)
        result.append(.animated(AnimatedCache(emote: emote, rect: dst)))
      }
      try flush(captions)
      layers = result
      duration = longest
    }

    /// Pixels held by the static layers (bounded-memory check).
    var stillPixels: Int {
      layers.reduce(0) { total, layer in
        guard case .still(let image) = layer else { return total }
        return total + Int(image.extent.width * image.extent.height)
      }
    }

    func composite(over base: CIImage, at time: TimeInterval) -> CIImage {
      layers.reduce(base) { frame, layer in
        switch layer {
        case .still(let image): return image.composited(over: frame)
        case .animated(let cache):
          guard let ci = cache.image(at: time) else { return frame }
          return ci.composited(over: frame)
        }
      }
    }

    /// Animated photos travel as ordinary silent videos. No extra data or
    /// network calls are needed on the receiving phone. A send is written
    /// once, in the send format (`MediaCompressor.videoExport`'s size, a
    /// network-optimized MP4 without metadata), and registered as final.
    static func movie(
      photo: UIImage, visible: CGRect, captions: [Caption], canvas: CGSize, markup: [Markup], target: ExportTarget
    ) async throws -> Capture {
      let bounds = target == .send ? MediaCompressor.maxVideoSize : CGSize(width: 1920, height: 720)
      let scale = min(1, CaptionRenderer.fitScale(visible.size, within: bounds))
      let size = CGSize(width: floor(visible.width * scale / 2) * 2, height: floor(visible.height * scale / 2) * 2)
      guard size.width > 0, size.height > 0 else { throw CaptionRenderer.Failure.missingFrame }
      let format = UIGraphicsImageRendererFormat()
      format.scale = 1
      format.opaque = true
      let sx = size.width / visible.width, sy = size.height / visible.height
      let cropped = UIGraphicsImageRenderer(size: size, format: format).image { _ in
        photo.draw(in: CGRect(x: -visible.minX * sx, y: -visible.minY * sy,
          width: photo.size.width * photo.scale * sx, height: photo.size.height * photo.scale * sy))
      }
      guard let cg = cropped.cgImage else { throw CaptionRenderer.Failure.encodingFailed }
      let overlay = try MotionOverlay(captions: captions, canvas: canvas, size: size, markup: markup)
      let send = target == .send
      let url = try CaptureStore.newFile(extension: send ? "mp4" : "mov")
      do {
        try await overlay.write(base: CIImage(cgImage: cg), size: size, to: url, send: send)
        let media = try await CaptureStore.videoMedia(url)
        if send { SendArtifacts.shared.register(url, kind: .video) }
        return Capture(fileURL: url, media: media)
      } catch {
        CaptureStore.remove(url)
        throw error
      }
    }

    private func write(base: CIImage, size: CGSize, to url: URL, send: Bool) async throws {
      let failed = CaptionRenderer.Failure.encodingFailed
      let writer = try AVAssetWriter(outputURL: url, fileType: send ? .mp4 : .mov)
      if send {
        writer.shouldOptimizeForNetworkUse = true
        writer.metadata = []
      }
      let input = AVAssetWriterInput(mediaType: .video, outputSettings: [
        AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: Int(size.width), AVVideoHeightKey: Int(size.height),
      ])
      let buffers = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: [
        kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
        kCVPixelBufferWidthKey as String: Int(size.width), kCVPixelBufferHeightKey as String: Int(size.height),
        kCVPixelBufferIOSurfacePropertiesKey as String: [:] as [String: Int],
      ])
      guard writer.canAdd(input) else { throw failed }
      writer.add(input)
      guard writer.startWriting() else { throw failed }
      defer { if writer.status == .writing { writer.cancelWriting() } }
      writer.startSession(atSourceTime: .zero)
      guard let pool = buffers.pixelBufferPool, let context = SendableContext.sRGB?.context else { throw failed }
      let fps: Int32 = 30
      let seconds = min(8, duration * ceil(3 / duration))
      for index in 0..<Int(ceil(seconds * Double(fps))) {
        try Task.checkCancellation()
        while !input.isReadyForMoreMediaData {
          guard writer.status == .writing else { throw failed }
          try await Task.sleep(for: .milliseconds(5))
        }
        try autoreleasepool {
          var buffer: CVPixelBuffer?
          guard CVPixelBufferPoolCreatePixelBuffer(nil, pool, &buffer) == kCVReturnSuccess, let buffer else { throw failed }
          let time = CMTime(value: CMTimeValue(index), timescale: fps)
          context.render(composite(over: base, at: time.seconds), to: buffer)
          guard buffers.append(buffer, withPresentationTime: time) else { throw failed }
        }
      }
      input.markAsFinished()
      await writer.finishWriting()
      guard writer.status == .completed else { throw failed }
    }
  }
#endif
