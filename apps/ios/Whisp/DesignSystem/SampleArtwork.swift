import AVFoundation
import SwiftUI
import UIKit

/// Rendered stand-in photos for the camera's sample source (previews, tests,
/// and the Simulator, which has no camera).
enum SampleArtwork {
  @MainActor
  static func photo(seed: Int) -> Data? {
    #if DEBUG
      if let url = DemoMedia.photo(seed: seed), let data = try? Data(contentsOf: url) { return data }
    #endif
    let renderer = ImageRenderer(content: Scene(seed: seed).frame(width: 1080, height: 1920))
    renderer.scale = 1
    return renderer.uiImage?.jpegData(compressionQuality: 0.9)
  }

  static let videoDuration: Double = 2
  static let videoSize = CGSize(width: 360, height: 640)

  /// Writes a short silent H.264 movie (a drifting sun over a gradient) for
  /// previews, tests, and the Simulator, which cannot record.
  static func writeVideo(to url: URL, seed: Int, size: CGSize = videoSize, transform: CGAffineTransform = .identity)
    async throws
  {
    if FileManager.default.fileExists(atPath: url.path(percentEncoded: false)) {
      try FileManager.default.removeItem(at: url)
    }
    #if DEBUG
      if let demo = DemoMedia.video(seed: seed) {
        try FileManager.default.copyItem(at: demo, to: url)
        return
      }
    #endif
    let writer = try AVAssetWriter(outputURL: url, fileType: url.pathExtension == "mp4" ? .mp4 : .mov)
    let input = AVAssetWriterInput(
      mediaType: .video,
      outputSettings: [
        AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: Int(size.width), AVVideoHeightKey: Int(size.height),
      ])
    input.transform = transform
    input.expectsMediaDataInRealTime = false
    let adaptor = AVAssetWriterInputPixelBufferAdaptor(
      assetWriterInput: input,
      sourcePixelBufferAttributes: [
        kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
        kCVPixelBufferWidthKey as String: Int(size.width), kCVPixelBufferHeightKey as String: Int(size.height),
      ])
    writer.add(input)
    guard writer.startWriting() else {
      throw writer.error ?? CocoaError(.fileWriteUnknown)
    }
    writer.startSession(atSourceTime: .zero)
    let fps: Int32 = 15
    let frames = Int(videoDuration * Double(fps))
    let hues: [CGFloat] = [0.62, 0.52, 0.85]
    let hue = hues[abs(seed) % hues.count]
    for frame in 0..<frames {
      while !input.isReadyForMoreMediaData { try await Task.sleep(for: .milliseconds(5)) }
      guard let pool = adaptor.pixelBufferPool else { throw CocoaError(.fileWriteUnknown) }
      var buffer: CVPixelBuffer?
      CVPixelBufferPoolCreatePixelBuffer(nil, pool, &buffer)
      guard let buffer else { throw CocoaError(.fileWriteUnknown) }
      CVPixelBufferLockBaseAddress(buffer, [])
      if let context = CGContext(
        data: CVPixelBufferGetBaseAddress(buffer), width: Int(size.width), height: Int(size.height), bitsPerComponent: 8,
        bytesPerRow: CVPixelBufferGetBytesPerRow(buffer), space: CGColorSpaceCreateDeviceRGB(),
        bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue)
      {
        let progress = CGFloat(frame) / CGFloat(frames)
        context.setFillColor(UIColor(hue: hue, saturation: 0.6, brightness: 0.35, alpha: 1).cgColor)
        context.fill(CGRect(origin: .zero, size: size))
        context.setFillColor(UIColor(hue: 0.08, saturation: 0.7, brightness: 1, alpha: 1).cgColor)
        let radius = size.width * 0.18
        context.fillEllipse(
          in: CGRect(
            x: size.width * (0.2 + 0.6 * progress) - radius, y: size.height * 0.45 - radius, width: radius * 2,
            height: radius * 2))
      }
      CVPixelBufferUnlockBaseAddress(buffer, [])
      adaptor.append(buffer, withPresentationTime: CMTime(value: CMTimeValue(frame), timescale: fps))
    }
    input.markAsFinished()
    await writer.finishWriting()
    if writer.status != .completed { throw writer.error ?? CocoaError(.fileWriteUnknown) }
  }

  /// A dusk landscape whose palette shifts with `seed`.
  struct Scene: View {
    var seed = 0

    var body: some View {
      #if DEBUG
        if let url = DemoMedia.photo(seed: seed), let image = UIImage(contentsOfFile: url.path(percentEncoded: false)) {
          Color.clear.overlay { Image(uiImage: image).resizable().scaledToFill() }.clipped()
        } else {
          drawn
        }
      #else
        drawn
      #endif
    }

    private var drawn: some View {
      let palettes: [[Color]] = [
        [.init(red: 0.10, green: 0.11, blue: 0.30), .init(red: 0.95, green: 0.45, blue: 0.35), .init(red: 1.0, green: 0.78, blue: 0.45)],
        [.init(red: 0.05, green: 0.20, blue: 0.30), .init(red: 0.30, green: 0.70, blue: 0.75), .init(red: 0.95, green: 0.90, blue: 0.70)],
        [.init(red: 0.20, green: 0.08, blue: 0.25), .init(red: 0.75, green: 0.30, blue: 0.60), .init(red: 1.0, green: 0.60, blue: 0.50)],
      ]
      let colors = palettes[abs(seed) % palettes.count]
      return GeometryReader { proxy in
        let size = proxy.size
        ZStack {
          LinearGradient(colors: colors, startPoint: .top, endPoint: .bottom)
          Circle()
            .fill(.white.opacity(0.85))
            .frame(width: size.width * 0.32)
            .blur(radius: 6)
            .position(x: size.width * 0.62, y: size.height * 0.56)
          Ridge(height: 0.30, phase: 0.2)
            .fill(colors[0].opacity(0.75))
          Ridge(height: 0.20, phase: 1.4)
            .fill(colors[0])
        }
      }
    }
  }

  private struct Ridge: Shape {
    var height: CGFloat
    var phase: CGFloat

    func path(in rect: CGRect) -> Path {
      var path = Path()
      let base = rect.maxY - rect.height * height
      path.move(to: CGPoint(x: rect.minX, y: rect.maxY))
      for step in stride(from: 0, through: 1, by: 0.02) {
        let x = rect.minX + rect.width * step
        let y = base - sin(step * 7 + phase) * rect.height * 0.035 - sin(step * 17 + phase * 2) * rect.height * 0.012
        path.addLine(to: CGPoint(x: x, y: y))
      }
      path.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY))
      path.closeSubpath()
      return path
    }
  }
}

#Preview {
  SampleArtwork.Scene(seed: 0).ignoresSafeArea()
}

#if DEBUG
  /// Real photos and videos for demos and design renders: the files in the
  /// directory named by the `WHISP_DEMO_MEDIA` environment variable or the
  /// `-WhispDemoMedia <dir>` launch argument (`photo-*.jpg`, `video-*.mp4`).
  /// Never bundled; without either the drawn samples are used.
  enum DemoMedia {
    private static var directoryPath: String? {
      let info = ProcessInfo.processInfo
      if let path = info.environment["WHISP_DEMO_MEDIA"], !path.isEmpty { return path }
      guard let index = info.arguments.firstIndex(of: "-WhispDemoMedia"), info.arguments.indices.contains(index + 1)
      else { return nil }
      return info.arguments[index + 1]
    }

    private static func files(_ prefix: String) -> [URL] {
      guard let path = directoryPath else { return [] }
      let directory = URL(filePath: path, directoryHint: .isDirectory)
      let names = (try? FileManager.default.contentsOfDirectory(atPath: path)) ?? []
      return names.filter { $0.hasPrefix(prefix) }.sorted().map { directory.appending(path: $0) }
    }

    static func photo(seed: Int) -> URL? {
      let photos = files("photo-")
      return photos.isEmpty ? nil : photos[abs(seed) % photos.count]
    }

    static func video(seed: Int) -> URL? {
      let videos = files("video-")
      return videos.isEmpty ? nil : videos[abs(seed) % videos.count]
    }
  }
#endif
