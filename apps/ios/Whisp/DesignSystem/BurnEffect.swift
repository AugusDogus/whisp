import SwiftUI
import Synchronization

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

  private struct ProfileCache {
    var progress: Double = .nan
    var minX: CGFloat = .nan
    var maxX: CGFloat = .nan
    var minY: CGFloat = .nan
    var maxY: CGFloat = .nan
    var basePoints: [CGPoint] = []
    var scratchPoints: [CGPoint] = []
    var basePath: CGPath?
  }

  /// BurnDissolve draws 5 BurnFront layers at the same (progress, rect) with different `reach`
  /// offsets. Sharing the computed front profile avoids repeating 100% of noise math 5x per frame,
  /// and reusing a scratch buffer eliminates per-layer array allocations.
  private nonisolated static let cache = Mutex(ProfileCache())

  nonisolated func path(in rect: CGRect) -> Path {
    let cg: CGPath = Self.cache.withLock { c in
      if c.progress != progress || c.minX != rect.minX || c.maxX != rect.maxX
        || c.minY != rect.minY || c.maxY != rect.maxY || c.basePath == nil
      {
        // From just below the bottom (nothing burned) to above the top (all gone).
        let base = rect.maxY + Self.height - progress * (rect.height + 2 * Self.height)
        let row = Double(base)

        // Precompute row-invariant Y interpolation for all 3 octaves once per frame.
        let y0 = row / 70.0; let iy0 = y0.rounded(.down); let fy0 = y0 - iy0; let uy0 = fy0 * fy0 * (3 - 2 * fy0)
        let y1 = row / 18.0; let iy1 = y1.rounded(.down); let fy1 = y1 - iy1; let uy1 = fy1 * fy1 * (3 - 2 * fy1)
        let y2 = row / 6.0; let iy2 = y2.rounded(.down); let fy2 = y2 - iy2; let uy2 = fy2 * fy2 * (3 - 2 * fy2)

        var ix0Prev = Double.nan; var a0 = 0.0; var b0 = 0.0
        var ix1Prev = Double.nan; var a1 = 0.0; var b1 = 0.0
        var ix2Prev = Double.nan; var a2 = 0.0; var b2 = 0.0

        let steps = max(0, Int(floor((rect.maxX + 2 - rect.minX) / 2)) + 1)
        let total = steps + 2
        if c.basePoints.count != total {
          c.basePoints = [CGPoint](repeating: .zero, count: total)
          c.scratchPoints = [CGPoint](repeating: .zero, count: total)
        }
        c.basePoints.withUnsafeMutableBufferPointer { buf in
          buf[0] = CGPoint(x: rect.minX, y: rect.minY)
          var idx = 1
          var x = rect.minX
          while x <= rect.maxX + 2 {
            let px = Double(x)

            // Octave 0 (scale 70)
            let sx0 = px / 70.0
            let ix0 = sx0.rounded(.down)
            if ix0 != ix0Prev {
              if ix0 == ix0Prev + 1 {
                a0 = b0
                let h1 = BurnNoise.hash(ix0 + 1, iy0); let h2 = BurnNoise.hash(ix0 + 1, iy0 + 1)
                b0 = h1 + (h2 - h1) * uy0
              } else {
                let h0 = BurnNoise.hash(ix0, iy0); let h2 = BurnNoise.hash(ix0, iy0 + 1)
                a0 = h0 + (h2 - h0) * uy0
                let h1 = BurnNoise.hash(ix0 + 1, iy0); let h3 = BurnNoise.hash(ix0 + 1, iy0 + 1)
                b0 = h1 + (h3 - h1) * uy0
              }
              ix0Prev = ix0
            }
            let fx0 = sx0 - ix0
            let n0 = a0 + (b0 - a0) * (fx0 * fx0 * (3 - 2 * fx0))

            // Octave 1 (scale 18, offset 31)
            let sx1 = px / 18.0 + 31.0
            let ix1 = sx1.rounded(.down)
            if ix1 != ix1Prev {
              if ix1 == ix1Prev + 1 {
                a1 = b1
                let h1 = BurnNoise.hash(ix1 + 1, iy1); let h2 = BurnNoise.hash(ix1 + 1, iy1 + 1)
                b1 = h1 + (h2 - h1) * uy1
              } else {
                let h0 = BurnNoise.hash(ix1, iy1); let h2 = BurnNoise.hash(ix1, iy1 + 1)
                a1 = h0 + (h2 - h0) * uy1
                let h1 = BurnNoise.hash(ix1 + 1, iy1); let h3 = BurnNoise.hash(ix1 + 1, iy1 + 1)
                b1 = h1 + (h3 - h1) * uy1
              }
              ix1Prev = ix1
            }
            let fx1 = sx1 - ix1
            let n1 = a1 + (b1 - a1) * (fx1 * fx1 * (3 - 2 * fx1))

            // Octave 2 (scale 6, offset 7)
            let sx2 = px / 6.0 + 7.0
            let ix2 = sx2.rounded(.down)
            if ix2 != ix2Prev {
              if ix2 == ix2Prev + 1 {
                a2 = b2
                let h1 = BurnNoise.hash(ix2 + 1, iy2); let h2 = BurnNoise.hash(ix2 + 1, iy2 + 1)
                b2 = h1 + (h2 - h1) * uy2
              } else {
                let h0 = BurnNoise.hash(ix2, iy2); let h2 = BurnNoise.hash(ix2, iy2 + 1)
                a2 = h0 + (h2 - h0) * uy2
                let h1 = BurnNoise.hash(ix2 + 1, iy2); let h3 = BurnNoise.hash(ix2 + 1, iy2 + 1)
                b2 = h1 + (h3 - h1) * uy2
              }
              ix2Prev = ix2
            }
            let fx2 = sx2 - ix2
            let n2 = a2 + (b2 - a2) * (fx2 * fx2 * (3 - 2 * fx2))

            buf[idx] = CGPoint(x: x, y: base - (n0 * 40 + n1 * 14 + n2 * 4))
            idx += 1
            x += 2
          }
          buf[idx] = CGPoint(x: rect.maxX + 2, y: rect.minY)
        }
        let built = CGMutablePath()
        built.addLines(between: c.basePoints)
        built.closeSubpath()
        c.progress = progress
        c.minX = rect.minX
        c.maxX = rect.maxX
        c.minY = rect.minY
        c.maxY = rect.maxY
        c.basePath = built.copy() ?? built
      }

      if reach == 0, let existing = c.basePath { return existing }
      let count = c.basePoints.count
      let last = count - 1
      c.basePoints.withUnsafeBufferPointer { src in
        c.scratchPoints.withUnsafeMutableBufferPointer { dst in
          dst[0] = src[0]
          var i = 1
          while i < last {
            let p = src[i]
            dst[i] = CGPoint(x: p.x, y: p.y + reach)
            i += 1
          }
          dst[last] = src[last]
        }
      }
      let shifted = CGMutablePath()
      shifted.addLines(between: c.scratchPoints)
      shifted.closeSubpath()
      return shifted.copy() ?? shifted
    }
    return Path(cg)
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
    // One layer and one blur pass for every spark, instead of a blurred view each.
    Canvas { context, size in
      context.addFilter(.blur(radius: 0.6))
      for spark in Self.sparks {
        let t = (progress - spark.start) / 0.45
        guard t > 0, t < 1 else { continue }
        let center = CGPoint(
          x: size.width * (spark.x + 0.04 * sin(t * 6 + spark.x * 9)),
          y: size.height * spark.y - 140 * t)
        let rect = CGRect(
          x: center.x - spark.size / 2, y: center.y - spark.size / 2, width: spark.size, height: spark.size)
        context.opacity = sin(t * .pi)
        context.fill(Path(ellipseIn: rect), with: .color(t < 0.4 ? Theme.Fire.flare : Theme.Fire.ember))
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
