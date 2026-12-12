import CoreGraphics
import Foundation
import ImageIO
import Testing
import UniformTypeIdentifiers

/// Compares a render with its committed reference, as Android's Roborazzi
/// goldens are compared (apps/android/.../ScreenshotOptions.kt):
///
/// - A pixel matches when some reference pixel up to 1 px away is within
///   `channelTolerance` on every channel, which absorbs edges and glass
///   rasterized a subpixel apart.
/// - Up to `changeThreshold` (0.5%) of the pixels may still differ. That
///   passes scattered antialiasing noise but fails a missing or moved row, a
///   changed color, or different spacing.
///
/// References are 1x PNGs in `WhispTests/__Snapshots__/<iPhone|iPad>/`.
/// Record them with `TEST_RUNNER_WHISP_RECORD_SNAPSHOTS=1` on `xcodebuild test`
/// after an intended change, and look at them before committing.
enum SnapshotComparison {
  static let channelTolerance = 10
  static let shift = 1
  static let changeThreshold = 0.005

  /// RGBA8 pixels of an image, premultiplied, in sRGB.
  struct Bitmap: Equatable {
    let width: Int
    let height: Int
    let bytes: [UInt8]

    init?(_ image: CGImage) {
      width = image.width
      height = image.height
      var bytes = [UInt8](repeating: 0, count: width * height * 4)
      let drawn = bytes.withUnsafeMutableBytes { buffer -> Bool in
        guard
          let space = CGColorSpace(name: CGColorSpace.sRGB),
          let context = CGContext(
            data: buffer.baseAddress, width: image.width, height: image.height, bitsPerComponent: 8,
            bytesPerRow: image.width * 4, space: space, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
        else { return false }
        context.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
        return true
      }
      guard drawn else { return nil }
      self.bytes = bytes
    }
  }

  /// The fraction of pixels in `actual` with no match in `reference`, and a
  /// diff image marking them in red. Nil when the sizes differ.
  static func difference(_ actual: Bitmap, _ reference: Bitmap) -> (fraction: Double, diff: CGImage?)? {
    guard actual.width == reference.width, actual.height == reference.height else { return nil }
    let width = actual.width
    let height = actual.height
    var changed = 0
    var mask = [UInt8](repeating: 0, count: width * height * 4)
    actual.bytes.withUnsafeBufferPointer { a in
      reference.bytes.withUnsafeBufferPointer { r in
        func close(_ i: Int, _ j: Int) -> Bool {
          abs(Int(a[i]) - Int(r[j])) <= channelTolerance && abs(Int(a[i + 1]) - Int(r[j + 1])) <= channelTolerance
            && abs(Int(a[i + 2]) - Int(r[j + 2])) <= channelTolerance
            && abs(Int(a[i + 3]) - Int(r[j + 3])) <= channelTolerance
        }
        for y in 0..<height {
          for x in 0..<width {
            let i = (y * width + x) * 4
            if close(i, i) {
              // Faded copy of the render, for context.
              mask[i] = a[i] / 3 + 170
              mask[i + 1] = a[i + 1] / 3 + 170
              mask[i + 2] = a[i + 2] / 3 + 170
              mask[i + 3] = 255
              continue
            }
            var found = false
            search: for dy in -shift...shift {
              for dx in -shift...shift {
                let nx = x + dx
                let ny = y + dy
                guard nx >= 0, ny >= 0, nx < width, ny < height else { continue }
                if close(i, (ny * width + nx) * 4) {
                  found = true
                  break search
                }
              }
            }
            if found {
              mask[i] = a[i] / 3 + 170
              mask[i + 1] = a[i + 1] / 3 + 170
              mask[i + 2] = a[i + 2] / 3 + 170
            } else {
              changed += 1
              mask[i] = 255
              mask[i + 1] = 0
              mask[i + 2] = 0
            }
            mask[i + 3] = 255
          }
        }
      }
    }
    return (Double(changed) / Double(width * height), image(width: width, height: height, bytes: mask))
  }

  static func image(width: Int, height: Int, bytes: [UInt8]) -> CGImage? {
    guard let space = CGColorSpace(name: CGColorSpace.sRGB), let provider = CGDataProvider(data: Data(bytes) as CFData)
    else { return nil }
    return CGImage(
      width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: width * 4, space: space,
      bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedLast.rawValue), provider: provider, decode: nil,
      shouldInterpolate: false, intent: .defaultIntent)
  }

  /// `image` drawn at `scale` of its size (the 1x reference of a 2x render).
  static func scaled(_ image: CGImage, by scale: CGFloat) -> CGImage? {
    let width = Int((CGFloat(image.width) * scale).rounded())
    let height = Int((CGFloat(image.height) * scale).rounded())
    guard
      let space = CGColorSpace(name: CGColorSpace.sRGB),
      let context = CGContext(
        data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4, space: space,
        bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
    else { return nil }
    context.interpolationQuality = .high
    context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
    return context.makeImage()
  }

  static func png(_ image: CGImage) -> Data? {
    let data = NSMutableData()
    guard let destination = CGImageDestinationCreateWithData(data, UTType.png.identifier as CFString, 1, nil) else {
      return nil
    }
    CGImageDestinationAddImage(destination, image, nil)
    return CGImageDestinationFinalize(destination) ? data as Data : nil
  }

  static func load(_ url: URL) -> CGImage? {
    guard let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
    return CGImageSourceCreateImageAtIndex(source, 0, nil)
  }

  /// Whether this run records references instead of comparing.
  static var isRecording: Bool {
    ProcessInfo.processInfo.environment["WHISP_RECORD_SNAPSHOTS"] == "1"
  }

  /// Compares `render` (2x) with the reference `name` in `references`,
  /// recording it when asked or when there is none yet. Failures leave the
  /// render and a diff in `failures` for review.
  static func verify(
    _ render: CGImage, named name: String, references: URL, failures: URL, changeThreshold: Double = Self.changeThreshold,
    sourceLocation: SourceLocation = #_sourceLocation
  ) throws {
    let actual = try #require(scaled(render, by: 0.5), "\(name): couldn't scale the render", sourceLocation: sourceLocation)
    let reference = references.appending(path: "\(name).png")
    let exists = FileManager.default.fileExists(atPath: reference.path(percentEncoded: false))
    if isRecording || !exists {
      try FileManager.default.createDirectory(at: references, withIntermediateDirectories: true)
      try #require(png(actual), sourceLocation: sourceLocation).write(to: reference)
      if !exists, !isRecording {
        Issue.record(
          "\(name): no reference yet, so one was recorded at \(reference.lastPathComponent). Look at it and commit it.",
          sourceLocation: sourceLocation)
      }
      return
    }
    let expected = try #require(load(reference), "\(name): unreadable reference", sourceLocation: sourceLocation)
    let a = try #require(Bitmap(actual), sourceLocation: sourceLocation)
    let b = try #require(Bitmap(expected), sourceLocation: sourceLocation)
    guard let (fraction, diff) = difference(a, b) else {
      try writeFailure(actual, diff: nil, name: name, to: failures)
      Issue.record(
        "\(name): rendered \(a.width)x\(a.height) but the reference is \(b.width)x\(b.height). Re-record if the size change is intended.",
        sourceLocation: sourceLocation)
      return
    }
    if fraction > changeThreshold {
      try writeFailure(actual, diff: diff, name: name, to: failures)
      Issue.record(
        "\(name): \(String(format: "%.2f", fraction * 100))% of pixels differ from the reference (limit \(changeThreshold * 100)%). The render and a diff are in \(failures.path(percentEncoded: false)); re-record if the change is intended.",
        sourceLocation: sourceLocation)
    }
  }

  private static func writeFailure(_ actual: CGImage, diff: CGImage?, name: String, to directory: URL) throws {
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    if let data = png(actual) { try data.write(to: directory.appending(path: "\(name).png")) }
    if let diff, let data = png(diff) { try data.write(to: directory.appending(path: "\(name)-diff.png")) }
  }
}

@Suite struct SnapshotComparisonTests {
  private func bitmap(_ width: Int, _ height: Int, _ fill: (Int, Int) -> [UInt8]) throws -> SnapshotComparison.Bitmap {
    var bytes: [UInt8] = []
    for y in 0..<height { for x in 0..<width { bytes += fill(x, y) } }
    let image = try #require(SnapshotComparison.image(width: width, height: height, bytes: bytes))
    return try #require(SnapshotComparison.Bitmap(image))
  }

  @Test func identicalAndSubpixelShiftedImagesMatch() throws {
    let edge = try bitmap(20, 20) { x, _ in x < 10 ? [0, 0, 0, 255] : [255, 255, 255, 255] }
    let shifted = try bitmap(20, 20) { x, _ in x < 11 ? [0, 0, 0, 255] : [255, 255, 255, 255] }
    #expect(SnapshotComparison.difference(edge, edge)?.fraction == 0)
    #expect(SnapshotComparison.difference(shifted, edge)?.fraction == 0, "an edge one pixel off still matches")
  }

  @Test func aChangedRegionIsCounted() throws {
    let plain = try bitmap(10, 10) { _, _ in [255, 255, 255, 255] }
    let marked = try bitmap(10, 10) { x, y in x < 5 && y < 2 ? [200, 0, 0, 255] : [255, 255, 255, 255] }
    #expect(SnapshotComparison.difference(marked, plain)?.fraction == 0.1)
    let tall = try bitmap(10, 11) { _, _ in [255, 255, 255, 255] }
    #expect(SnapshotComparison.difference(tall, plain) == nil)
  }
}
