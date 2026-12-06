import SwiftUI

/// Slowly drifting smoke-and-ember backdrop. Static with Reduce Motion.
struct AmbientBackground: View {
  /// Nine mesh colors, row by row.
  var colors: [Color] = [
    Theme.Ink.deep, Theme.Ink.smoke, Theme.Ink.deep,
    Theme.Ink.dusk, Theme.Ink.emberGlow, Theme.Ink.smoke,
    Theme.Ink.deep, Theme.Ink.emberDeep, Theme.Ink.deep,
  ]

  var body: some View {
    AmbientClock { time in mesh(time: time) }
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

/// The Friends hearth: a warm glow behind the title and the New rail whose
/// strength follows how many whisps are waiting. Calm at zero, warm at five.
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
    // [base, warm, tint, ember]: brightest heat sits top center.
    return colorScheme == .dark
      ? [h[0], h[3], h[1], h[1], h[2], h[0], h[0], h[0], h[0]]
      : [h[0], h[1], h[2], h[3], h[1], h[0], h[3], h[3], h[3]]
  }
}

#Preview {
  AmbientBackground()
}
