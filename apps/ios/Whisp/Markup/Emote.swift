#if DEBUG
  import ImageIO
  import UIKit

  /// Immutable frames shared by the picker, the editor and background video export.
  /// Frame deadlines, rather than a frame rate, preserve uneven WebP delays.
  final class Emote: Equatable, Sendable {
    private let first: UIImage
    private let ends: [TimeInterval]
    private let images: [UIImage]
    let byteCount: Int
    var size: CGSize { first.size }
    let duration: TimeInterval
    var animated: Bool { !images.isEmpty }

    private nonisolated(unsafe) static let decodeOptions: CFDictionary = [kCGImageSourceShouldCacheImmediately: true] as CFDictionary
    static let maxPixelBudget = 2 * 1024 * 1024
    static let maxDecodedBytes = 8 * 1024 * 1024

    static func == (lhs: Emote, rhs: Emote) -> Bool { lhs === rhs }

    init(still: UIImage) {
      first = still
      ends = []
      images = []
      duration = 0
      byteCount = still.cgImage.map { $0.bytesPerRow * $0.height } ?? 0
    }

    private init(first: UIImage, ends: [TimeInterval], images: [UIImage], byteCount: Int) {
      self.first = first
      self.ends = ends
      self.images = images
      self.duration = ends.last ?? 0
      self.byteCount = byteCount
    }

    func frame(at time: TimeInterval) -> UIImage {
      let count = ends.count
      guard count > 0, duration > 0 else { return first }
      var position = time.truncatingRemainder(dividingBy: duration)
      if position < 0 { position += duration }
      // Binary search for the first deadline strictly greater than `position`.
      var lo = 0
      var hi = count - 1
      while lo < hi {
        let mid = (lo + hi) >> 1
        if position < ends[mid] {
          hi = mid
        } else {
          lo = mid + 1
        }
      }
      return images[lo]
    }

    static func decode(_ data: Data) throws -> Emote {
      let invalid = URLError(.cannotDecodeContentData)
      guard let source = CGImageSourceCreateWithData(data as CFData, nil),
        CGImageSourceGetType(source) as String? == "org.webmproject.webp"
      else { throw invalid }
      let count = CGImageSourceGetCount(source)
      guard (1...360).contains(count) else { throw invalid }

      // Validate frame 0 dimensions & total pixel budget upfront before allocating any decoded bitmaps.
      guard let firstInfo = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
        let firstW = firstInfo[kCGImagePropertyPixelWidth] as? Int, (1...512).contains(firstW),
        let firstH = firstInfo[kCGImagePropertyPixelHeight] as? Int, (1...512).contains(firstH),
        firstW * firstH * count <= maxPixelBudget
      else { throw invalid }

      if count == 1 {
        try Task.checkCancellation()
        guard let cg = CGImageSourceCreateImageAtIndex(source, 0, decodeOptions) else { throw invalid }
        return Emote(still: UIImage(cgImage: cg))
      }

      var ends: [TimeInterval] = []
      var images: [UIImage] = []
      ends.reserveCapacity(count)
      images.reserveCapacity(count)
      var bytes = 0
      var end: TimeInterval = 0

      for index in 0..<count {
        if (index & 7) == 0 { try Task.checkCancellation() }
        let info: [CFString: Any]
        if index == 0 {
          info = firstInfo
        } else {
          guard let props = CGImageSourceCopyPropertiesAtIndex(source, index, nil) as? [CFString: Any],
            let width = props[kCGImagePropertyPixelWidth] as? Int, (1...512).contains(width),
            let height = props[kCGImagePropertyPixelHeight] as? Int, (1...512).contains(height),
            width * height * count <= maxPixelBudget
          else { throw invalid }
          info = props
        }
        guard let cg = CGImageSourceCreateImageAtIndex(source, index, decodeOptions) else { throw invalid }
        bytes += cg.bytesPerRow * cg.height
        guard bytes <= maxDecodedBytes else { throw invalid }
        let properties = info[kCGImagePropertyWebPDictionary] as? [CFString: NSNumber]
        let delay = properties?[kCGImagePropertyWebPUnclampedDelayTime] ?? properties?[kCGImagePropertyWebPDelayTime]
        end += max(0.02, delay?.doubleValue ?? 0.1)
        ends.append(end)
        images.append(UIImage(cgImage: cg))
      }
      guard let first = images.first else { throw invalid }
      return Emote(first: first, ends: ends, images: images, byteCount: bytes)
    }
  }
#endif
