import SwiftUI

/// Burns a view away upward as `progress` goes from 0 to 1: one ragged
/// front (`BurnFront`) rises from the bottom. Just below the surviving paper
/// sits a dark char rim about 3.5 pt wide, then a white-hot line and flare
/// (added to what's beneath, so they light the next whisp) and a soft ember
/// glow, and a few sparks lift off the front. What survives drifts up 18 pt.
/// Purely cosmetic: it never gates input or acknowledgement.
struct BurnDissolve: ViewModifier, Animatable {
  var progress: Double

  nonisolated var animatableData: Double {
    get { progress }
    set { progress = newValue }
  }

  /// Char, the paper's own edge.
  private static let char = Theme.Fire.char

  func body(content: Content) -> some View {
    let lift = -18 * progress
    content
      .offset(y: lift)
      .mask { BurnFront(progress: progress) }
      .background {
        ZStack {
          // The glow below the front, laid over (not added to) what's
          // beneath, so it stays ember over a cool backdrop.
          BurnFront(progress: progress, reach: 26)
            .fill(Theme.Fire.ember)
            .blur(radius: 7)
            .opacity(0.8)
          ZStack {
            BurnFront(progress: progress, reach: 10).fill(Theme.Fire.flare).blur(radius: 2)
            BurnFront(progress: progress, reach: 6).fill(.white).blur(radius: 0.6)
          }
          .blendMode(.plusLighter)
          BurnFront(progress: progress, reach: 3.5).fill(Self.char)
        }
        .offset(y: lift)
        .opacity(progress > 0 && progress < 1 ? 1 : 0)
      }
      .overlay { Sparks(progress: progress).offset(y: lift) }
  }
}

/// What has not burned yet: everything above a ragged front, plus `reach`
/// points below it. The front is a slow 70 pt swell up to 40 pt tall, 18 pt
/// teeth and 6 pt grain of value noise across the width, sampled at the
/// front's height so its profile shifts as it climbs. A height per x, so the
/// burn is always one front, never patches scattered over the frame.
struct BurnFront: Shape {
  var progress: Double
  var reach: CGFloat = 0

  nonisolated var animatableData: Double {
    get { progress }
    set { progress = newValue }
  }

  /// The most the front reaches above its baseline.
  static let height: CGFloat = 40 + 14 + 4

  nonisolated func path(in rect: CGRect) -> Path {
    // From just below the bottom (nothing burned) to above the top (all gone).
    let base = rect.maxY + Self.height - progress * (rect.height + 2 * Self.height)
    let row = Double(base)
    var path = Path()
    path.move(to: CGPoint(x: rect.minX, y: rect.minY))
    var x = rect.minX
    while x <= rect.maxX + 2 {
      let px = Double(x)
      let rise =
        BurnNoise.noise(px / 70, row / 70) * 40 + BurnNoise.noise(px / 18 + 31, row / 18) * 14
        + BurnNoise.noise(px / 6 + 7, row / 6) * 4
      path.addLine(to: CGPoint(x: x, y: base - rise + reach))
      x += 2
    }
    path.addLine(to: CGPoint(x: rect.maxX + 2, y: rect.minY))
    path.closeSubpath()
    return path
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
    // Each spark leaves when the front passes its height.
    let y = 0.2 + 0.8 * b
    return Spark(x: a, y: y, size: 2 + 2.5 * c, start: 0.92 * (1 - y) + 0.02)
  }

  var body: some View {
    GeometryReader { proxy in
      ForEach(Array(Self.sparks.enumerated()), id: \.offset) { _, spark in
        let t = (progress - spark.start) / 0.45
        if t > 0, t < 1 {
          Circle()
            .fill(t < 0.4 ? Theme.Fire.flare : Theme.Fire.ember)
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

/// Deterministic noise for the burn: a frozen frame always looks the same.
enum BurnNoise {
  nonisolated static func hash(_ x: Double, _ y: Double) -> Double {
    let h = sin(x * 127.1 + y * 311.7) * 43758.5453
    return h - h.rounded(.down)
  }

  nonisolated static func noise(_ x: Double, _ y: Double) -> Double {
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
