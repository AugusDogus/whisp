import SwiftUI

/// Slowly drifting smoke-and-dusk backdrop. Static with Reduce Motion.
struct AmbientBackground: View {
  /// Nine mesh colors, row by row.
  var colors: [Color] = [
    Theme.Ink.deep, Theme.Ink.smoke, Theme.Ink.deep,
    Theme.Ink.dusk, Theme.Ink.duskGlow, Theme.Ink.smoke,
    Theme.Ink.deep, Theme.Ink.duskDeep, Theme.Ink.deep,
  ]

  var body: some View {
    AmbientClock { time in mesh(time: time) }
      // Blend in extended range, then dither: a dark mesh in 8 bits
      // posterizes into visible contour bands.
      .drawingGroup(opaque: true, colorMode: .extendedLinear)
      .overlay { Grain() }
      .ignoresSafeArea()
      .accessibilityHidden(true)
  }

  private func mesh(time: TimeInterval) -> some View {
    let t = Float(time.truncatingRemainder(dividingBy: 10_000) * 0.15)
    return MeshGradient(
      width: 3, height: 3,
      points: [
        [0, 0], [0.5, 0], [1, 0],
        [0, 0.55 + 0.06 * sin(t)], [0.5 + 0.14 * cos(t * 0.7), 0.62 + 0.08 * sin(t * 1.1)], [1, 0.5 + 0.07 * cos(t * 0.9)],
        [0, 1], [0.5 + 0.1 * sin(t * 0.5), 1], [1, 1],
      ],
      colors: colors,
      smoothsColors: true)
  }
}

/// The Friends hearth: a soft wash of light behind the title and the New rail whose
/// strength follows how many whisps are waiting. Calm at zero, brightest at five.
struct EmberGlow: View {
  let unread: Int
  var height: CGFloat = 340
  @Environment(\.colorScheme) private var colorScheme
  @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
  @Environment(\.isStill) private var isStill

  static func intensity(unread: Int) -> Double { 0.35 + 0.65 * Double(min(unread, 5)) / 5 }

  var body: some View {
    Group {
      if reduceTransparency {
        Color(.secondarySystemGroupedBackground).frame(height: height * 0.4)
      } else {
        AmbientBackground(colors: colors)
          .frame(height: height)
          .mask(LinearGradient(colors: [.black, .black.opacity(0.6), .clear], startPoint: .top, endPoint: .bottom))
          .opacity(Self.intensity(unread: unread))
          .animation(isStill ? nil : .smooth(duration: 0.8), value: unread)
      }
    }
    .frame(maxWidth: .infinity, alignment: .top)
    .ignoresSafeArea()
    .allowsHitTesting(false)
    .accessibilityHidden(true)
  }

  private var colors: [Color] {
    let h = colorScheme == .dark ? Theme.Hearth.dark : Theme.Hearth.light
    // [base, lift, soft, bright]: the brightest light sits top center.
    return colorScheme == .dark
      ? [h[0], h[3], h[1], h[1], h[2], h[0], h[0], h[0], h[0]]
      : [h[0], h[1], h[2], h[3], h[1], h[0], h[3], h[3], h[3]]
  }
}

/// Fine monochrome noise, a few percent strong, laid over smooth dark
/// gradients so they don't band. One noise pixel per screen pixel.
struct Grain: View {
  var opacity: Double = 0.035
  @Environment(\.displayScale) private var displayScale

  var body: some View {
    Image(decorative: Self.tile, scale: displayScale)
      .resizable(resizingMode: .tile)
      .opacity(opacity)
      .allowsHitTesting(false)
      .accessibilityHidden(true)
  }

  /// 128 x 128 white and black pixels from a fixed seed, so renders are stable.
  static let tile: CGImage = {
    let side = 128
    var state: UInt64 = 0x9E37_79B9_7F4A_7C15
    var pixels = [UInt8](repeating: 0, count: side * side * 2)
    for index in 0..<(side * side) {
      state = state &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
      let value = UInt8(truncatingIfNeeded: state >> 56)
      // Premultiplied: a white pixel's gray equals its alpha.
      let alpha = UInt8(min(255, abs(Int(value) - 128) * 2))
      pixels[index * 2] = value > 127 ? alpha : 0
      pixels[index * 2 + 1] = alpha
    }
    let provider = CGDataProvider(data: Data(pixels) as CFData)
    guard let provider,
      let image = CGImage(
        width: side, height: side, bitsPerComponent: 8, bitsPerPixel: 16, bytesPerRow: side * 2,
        space: CGColorSpaceCreateDeviceGray(),
        bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedLast.rawValue),
        provider: provider, decode: nil, shouldInterpolate: false, intent: .defaultIntent)
    else { preconditionFailure("A 128 x 128 gray and alpha image is always valid") }
    return image
  }()
}

extension View {
  /// Dithers this view's own shape (a radial halo, a glow) with `Grain`.
  func dithered(_ opacity: Double = 0.035) -> some View {
    overlay { Grain(opacity: opacity).mask { self } }
  }
}

#Preview {
  AmbientBackground()
}
