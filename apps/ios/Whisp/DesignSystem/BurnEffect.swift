import SwiftUI

/// Burns a view away upward with an ember edge as `progress` goes from 0 to
/// 1: a noise field, biased so the bottom goes first, is thresholded into a
/// mask; the band just below the threshold glows flare to ember; what
/// survives drifts up 18 pt. Purely cosmetic: it never gates input or
/// acknowledgement.
struct BurnDissolve: ViewModifier, Animatable {
  var progress: Double

  nonisolated var animatableData: Double {
    get { progress }
    set { progress = newValue }
  }

  func body(content: Content) -> some View {
    let threshold = progress * 1.1
    content
      .offset(y: -18 * progress)
      .mask { BurnNoise.mask(threshold: threshold) }
      .background {
        // The glowing edge: flare where it meets the photo, ember behind it.
        ZStack {
          Theme.ember
            .mask { BurnNoise.mask(threshold: threshold - 0.06) }
            .blur(radius: 3)
          Theme.flare
            .mask { BurnNoise.mask(threshold: threshold - 0.025) }
            .blur(radius: 1)
        }
        .offset(y: -18 * progress)
        .opacity(progress > 0 ? 1 : 0)
      }
  }
}

/// The burn's noise field: two octaves of value noise plus a vertical bias,
/// as a small grayscale image stretched over the view. Dark burns first.
enum BurnNoise {
  static let image: Image = {
    let width = 72
    let height = 128
    var pixels = [UInt8](repeating: 0, count: width * height)
    for y in 0..<height {
      for x in 0..<width {
        let u = Double(x) / Double(width)
        let v = Double(y) / Double(height)
        let n = noise(u * 7, v * 12) * 0.6 + noise(u * 22, v * 38) * 0.4
        let value = n * 0.42 + (1 - v) * 0.58
        pixels[y * width + x] = UInt8(max(0, min(255, value * 255)))
      }
    }
    let provider = CGDataProvider(data: Data(pixels) as CFData)
    guard let provider,
      let cgImage = CGImage(
        width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 8, bytesPerRow: width,
        space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.none.rawValue),
        provider: provider, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
    else { return Image(systemName: "square.fill") }
    return Image(decorative: cgImage, scale: 1)
  }()

  /// Opaque where the noise is at or above `threshold`.
  static func mask(threshold: Double) -> some View {
    image
      .resizable()
      .interpolation(.high)
      .brightness(0.5 - threshold)
      .contrast(40)
      .luminanceToAlpha()
  }

  private static func hash(_ x: Double, _ y: Double) -> Double {
    let h = sin(x * 127.1 + y * 311.7) * 43758.5453
    return h - h.rounded(.down)
  }

  private static func noise(_ x: Double, _ y: Double) -> Double {
    let ix = x.rounded(.down)
    let iy = y.rounded(.down)
    let fx = x - ix
    let fy = y - iy
    let ux = fx * fx * (3 - 2 * fx)
    let uy = fy * fy * (3 - 2 * fy)
    let a = hash(ix, iy)
    let b = hash(ix + 1, iy)
    let c = hash(ix, iy + 1)
    let d = hash(ix + 1, iy + 1)
    return (a + (b - a) * ux) + ((c + (d - c) * ux) - (a + (b - a) * ux)) * uy
  }
}

/// A fading, rising dissolve for what the burn can't draw (video) and for
/// Reduce Motion.
private struct FadeAway: ViewModifier, Animatable {
  var progress: Double
  var lifts: Bool

  nonisolated var animatableData: Double {
    get { progress }
    set { progress = newValue }
  }

  func body(content: Content) -> some View {
    content
      .blur(radius: lifts ? 16 * progress : 0)
      .offset(y: lifts ? -24 * progress : 0)
      .scaleEffect(lifts ? 1 + 0.03 * progress : 1 - 0.04 * progress)
      .opacity(1 - progress)
  }
}

/// What burns: a photo through the shader, or anything else as a fade.
enum BurnStyle {
  /// The shader; a 200 ms fade with Reduce Motion.
  case photo
  /// Blur, lift and fade (video can't go through SwiftUI shaders).
  case lift
  /// Shrink and fade (a discarded video).
  case shrink
}

/// Shows `content` once and burns it away, then calls `onFinish`.
struct Burning<Content: View>: View {
  var style: BurnStyle = .photo
  /// Burn length before Reduce Motion (the review discard runs at 60%).
  var duration: Double = 0.6
  var onFinish: () -> Void = {}
  @ViewBuilder var content: Content

  @Environment(\.accessibilityReduceMotion) private var reduceMotion
  @State private var progress: Double = 0

  var body: some View {
    Group {
      switch (style, reduceMotion) {
      case (.photo, false): content.modifier(BurnDissolve(progress: progress))
      case (.photo, true), (.shrink, true), (.lift, true): content.opacity(1 - progress)
      case (.lift, false): content.modifier(FadeAway(progress: progress, lifts: true))
      case (.shrink, false): content.modifier(FadeAway(progress: progress, lifts: false))
      }
    }
    .allowsHitTesting(false)
    .accessibilityHidden(true)
    .onAppear {
      let animation: Animation =
        switch (style, reduceMotion) {
        case (_, true): .easeOut(duration: 0.2)
        case (.photo, false): .easeIn(duration: duration)
        case (.lift, false): .easeOut(duration: 0.45)
        case (.shrink, false): .smooth(duration: 0.3)
        }
      withAnimation(animation) { progress = 1 } completion: { onFinish() }
    }
  }
}
