import SwiftUI

/// Burns a view away upward as `progress` goes from 0 to 1: a fine noise
/// field, biased so the bottom goes first, is thresholded into a mask. Just
/// outside the surviving edge sits a thin char rim, then a white-hot line,
/// flare and a fading ember glow (added to what's beneath, so it lights the
/// next whisp rather than painting over it), and a few sparks rise from the
/// front. What survives drifts up 18 pt. Purely cosmetic: it never gates
/// input or acknowledgement.
struct BurnDissolve: ViewModifier, Animatable {
  var progress: Double

  nonisolated var animatableData: Double {
    get { progress }
    set { progress = newValue }
  }

  /// Char, the paper's own edge.
  private static let char = Color(hex: 0x2A0E04)

  func body(content: Content) -> some View {
    let threshold = progress * 1.1
    let lift = -18 * progress
    content
      .offset(y: lift)
      .mask { BurnNoise.mask(threshold: threshold) }
      .background {
        ZStack {
          ZStack {
            Theme.ember
              .mask { BurnNoise.mask(threshold: threshold - 0.035) }
              .blur(radius: 2)
              .opacity(0.85)
            Theme.flare
              .mask { BurnNoise.mask(threshold: threshold - 0.018) }
              .blur(radius: 1)
            Color.white
              .mask { BurnNoise.mask(threshold: threshold - 0.009) }
              .blur(radius: 0.5)
          }
          .blendMode(.plusLighter)
          Self.char
            .mask { BurnNoise.mask(threshold: threshold - 0.004) }
            .opacity(0.8)
        }
        .offset(y: lift)
        .opacity(progress > 0 && progress < 1 ? 1 : 0)
      }
      .overlay { Sparks(progress: progress).offset(y: lift) }
  }
}

/// A few embers lifting off the burning front. Deterministic, so a frozen
/// frame always shows the same sparks.
private struct Sparks: View {
  let progress: Double

  private struct Spark {
    let x: Double
    let y: Double
    let size: Double
    let start: Double
  }

  private static let sparks: [Spark] = (0..<16).map { index in
    let a = BurnNoise.hash(Double(index), 1.7)
    let b = BurnNoise.hash(Double(index), 9.3)
    let c = BurnNoise.hash(Double(index), 4.1)
    // The front starts at the bottom, so do the sparks.
    return Spark(x: a, y: 0.45 + 0.55 * b, size: 2 + 2.5 * c, start: (1 - b) * 0.55)
  }

  var body: some View {
    GeometryReader { proxy in
      ForEach(Array(Self.sparks.enumerated()), id: \.offset) { _, spark in
        let t = (progress - spark.start) / 0.45
        if t > 0, t < 1 {
          Circle()
            .fill(t < 0.4 ? Theme.flare : Theme.ember)
            .frame(width: spark.size, height: spark.size)
            .blur(radius: 0.6)
            .opacity(sin(t * .pi))
            .position(
              x: proxy.size.width * (spark.x + 0.04 * sin(t * 6 + spark.x * 9)),
              y: proxy.size.height * spark.y - 140 * t)
        }
      }
    }
    .blendMode(.plusLighter)
    .allowsHitTesting(false)
  }
}

/// The burn's noise field: two octaves of value noise (about 28 pt and 9 pt
/// cells on a phone) plus a vertical bias, as a grayscale image stretched
/// over the view. Dark burns first.
enum BurnNoise {
  static let image: Image = {
    let width = 180
    let height = 390
    var pixels = [UInt8](repeating: 0, count: width * height)
    for y in 0..<height {
      for x in 0..<width {
        let u = Double(x) / Double(width)
        let v = Double(y) / Double(height)
        let n = noise(u * 14, v * 31) * 0.65 + noise(u * 45, v * 97) * 0.35
        let value = n * 0.4 + (1 - v) * 0.6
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
      .contrast(90)
      .luminanceToAlpha()
  }

  static func hash(_ x: Double, _ y: Double) -> Double {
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
