import CoreGraphics
import Foundation

/// The dominant color of a profile photo, picked as Material Color Utilities
/// picks a wallpaper seed: a 32 x 32 downsample of the circle a face shows,
/// k-means in CIELAB seeded from a coarse histogram, then MCU's `Score`
/// (excited hue proportion and chroma). The same approach as Android's
/// `AvatarColor` (MCU's `QuantizerCelebi` and `Score`).
enum AvatarColor {
  static let side = 32
  /// Clusters k-means starts from, at most.
  static let maxClusters = 16
  /// A source below this chroma is gray: the photo has no color.
  static let minimumChroma = 12.0

  /// The best source color of `image`, or nil when none is colorful enough.
  static func seed(of image: CGImage) -> UInt32? {
    score(quantize(pixels(of: image)))
  }

  /// The opaque pixels inside the inscribed circle of a `side` x `side`
  /// downsample (corners are cropped by every face, so they never count).
  static func pixels(of image: CGImage) -> [UInt32] {
    var buffer = [UInt8](repeating: 0, count: side * side * 4)
    let drawn: Bool = buffer.withUnsafeMutableBytes { bytes in
      guard
        let context = CGContext(
          data: bytes.baseAddress, width: side, height: side, bitsPerComponent: 8, bytesPerRow: side * 4,
          space: CGColorSpace(name: CGColorSpace.sRGB) ?? CGColorSpaceCreateDeviceRGB(),
          bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
      else { return false }
      context.interpolationQuality = .medium
      // Aspect fill, as a face crops it.
      let scale = CGFloat(side) / CGFloat(min(image.width, image.height))
      let width = CGFloat(image.width) * scale
      let height = CGFloat(image.height) * scale
      context.draw(
        image, in: CGRect(x: (CGFloat(side) - width) / 2, y: (CGFloat(side) - height) / 2, width: width, height: height))
      return true
    }
    guard drawn else { return [] }
    let radius = Double(side) / 2
    var pixels: [UInt32] = []
    pixels.reserveCapacity(side * side)
    for row in 0..<side {
      for column in 0..<side {
        let dx = Double(column) + 0.5 - radius
        let dy = Double(row) + 0.5 - radius
        guard dx * dx + dy * dy <= radius * radius else { continue }
        let offset = (row * side + column) * 4
        guard buffer[offset + 3] == 255 else { continue }
        pixels.append(UInt32(buffer[offset]) << 16 | UInt32(buffer[offset + 1]) << 8 | UInt32(buffer[offset + 2]))
      }
    }
    return pixels
  }

  /// Clusters `pixels` into at most `maxClusters` colors with their
  /// populations. Deterministic: seeds are the most populous 4-bit
  /// histogram cells, at least a few dE apart.
  static func quantize(_ pixels: [UInt32]) -> [UInt32: Int] {
    guard !pixels.isEmpty else { return [:] }
    var counts: [UInt32: Int] = [:]
    for pixel in pixels { counts[pixel & 0xFFFFFF, default: 0] += 1 }
    let colors = counts.keys.sorted()
    let points = colors.map(Lab.init(argb:))
    let weights = colors.map { counts[$0] ?? 0 }

    var cells: [UInt32: (sum: Lab, count: Int)] = [:]
    for (index, color) in colors.enumerated() {
      let cell = (color >> 4) & 0x0F0F0F
      let weight = Double(weights[index])
      let previous = cells[cell] ?? (Lab(l: 0, a: 0, b: 0), 0)
      cells[cell] = (previous.sum + points[index] * weight, previous.count + weights[index])
    }
    var centers: [Lab] = []
    for cell in cells.sorted(by: { $0.value.count != $1.value.count ? $0.value.count > $1.value.count : $0.key < $1.key }) {
      let mean = cell.value.sum * (1 / Double(cell.value.count))
      if centers.allSatisfy({ $0.distanceSquared(to: mean) > 25 }) { centers.append(mean) }
      if centers.count == maxClusters { break }
    }

    var assignment = [Int](repeating: 0, count: points.count)
    for _ in 0..<10 {
      var changed = false
      for (index, point) in points.enumerated() {
        var best = 0
        var bestDistance = Double.infinity
        for (cluster, center) in centers.enumerated() {
          let distance = point.distanceSquared(to: center)
          if distance < bestDistance {
            bestDistance = distance
            best = cluster
          }
        }
        if assignment[index] != best {
          assignment[index] = best
          changed = true
        }
      }
      var sums = [Lab](repeating: Lab(l: 0, a: 0, b: 0), count: centers.count)
      var populations = [Int](repeating: 0, count: centers.count)
      for (index, point) in points.enumerated() {
        sums[assignment[index]] = sums[assignment[index]] + point * Double(weights[index])
        populations[assignment[index]] += weights[index]
      }
      for cluster in centers.indices where populations[cluster] > 0 {
        centers[cluster] = sums[cluster] * (1 / Double(populations[cluster]))
      }
      if !changed { break }
    }

    var result: [UInt32: Int] = [:]
    for (index, _) in points.enumerated() {
      result[centers[assignment[index]].argb, default: 0] += weights[index]
    }
    return result
  }

  /// MCU's `Score` for a single color: the cluster with the best mix of
  /// excited hue proportion (70%) and chroma near 48, among clusters of
  /// at least `minimumChroma` whose hue family holds over 1% of the face.
  static func score(_ population: [UInt32: Int]) -> UInt32? {
    let total = Double(population.values.reduce(0, +))
    guard total > 0 else { return nil }
    let colors = population.keys.sorted().map { (argb: $0, hct: Hct(argb: $0), count: population[$0] ?? 0) }
    var hueProportions = [Double](repeating: 0, count: 360)
    for color in colors {
      hueProportions[Int(color.hct.hue) % 360] += Double(color.count) / total
    }
    var excited = [Double](repeating: 0, count: 360)
    for hue in 0..<360 where hueProportions[hue] > 0 {
      for neighbor in (hue - 14)..<(hue + 16) {
        excited[(neighbor + 360) % 360] += hueProportions[hue]
      }
    }
    var best: (argb: UInt32, score: Double)?
    for color in colors {
      let proportion = excited[Int(color.hct.hue.rounded()) % 360]
      guard color.hct.chroma >= minimumChroma, proportion > 0.01 else { continue }
      let chromaWeight = color.hct.chroma < 48 ? 0.1 : 0.3
      let score = proportion * 100 * 0.7 + (color.hct.chroma - 48) * chromaWeight
      if best.map({ score > $0.score }) ?? true { best = (color.argb, score) }
    }
    return best?.argb
  }
}

/// CIELAB, for clustering photo colors by how different they look.
private struct Lab {
  var l: Double
  var a: Double
  var b: Double

  init(l: Double, a: Double, b: Double) {
    self.l = l
    self.a = a
    self.b = b
  }

  init(argb: UInt32) {
    let (x, y, z) = ColorMath.xyz(argb: argb)
    let fx = Self.f(x / 95.047)
    let fy = Self.f(y / 100)
    let fz = Self.f(z / 108.883)
    l = 116 * fy - 16
    a = 500 * (fx - fy)
    b = 200 * (fy - fz)
  }

  var argb: UInt32 {
    let fy = (l + 16) / 116
    let fx = a / 500 + fy
    let fz = fy - b / 200
    return ColorMath.argb(x: Self.inverse(fx) * 95.047, y: Self.inverse(fy) * 100, z: Self.inverse(fz) * 108.883)
      & 0xFFFFFF
  }

  func distanceSquared(to other: Lab) -> Double {
    (l - other.l) * (l - other.l) + (a - other.a) * (a - other.a) + (b - other.b) * (b - other.b)
  }

  static func + (lhs: Lab, rhs: Lab) -> Lab { Lab(l: lhs.l + rhs.l, a: lhs.a + rhs.a, b: lhs.b + rhs.b) }
  static func * (lhs: Lab, rhs: Double) -> Lab { Lab(l: lhs.l * rhs, a: lhs.a * rhs, b: lhs.b * rhs) }

  private static func f(_ t: Double) -> Double {
    t > 216.0 / 24389 ? cbrt(t) : (24389.0 / 27 * t + 16) / 116
  }

  private static func inverse(_ ft: Double) -> Double {
    let cube = ft * ft * ft
    return cube > 216.0 / 24389 ? cube : (116 * ft - 16) / (24389.0 / 27)
  }
}
