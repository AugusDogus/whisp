import SwiftUI

/// Slowly drifting smoke-and-ember backdrop. Static with Reduce Motion.
struct AmbientBackground: View {
  @Environment(\.accessibilityReduceMotion) private var reduceMotion

  var body: some View {
    Group {
      if reduceMotion {
        mesh(time: 0)
      } else {
        TimelineView(.animation(minimumInterval: 1 / 30)) { context in
          mesh(time: context.date.timeIntervalSinceReferenceDate)
        }
      }
    }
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
      colors: [
        Theme.Ink.deep, Theme.Ink.smoke, Theme.Ink.deep,
        Theme.Ink.dusk, Theme.Ink.emberGlow, Theme.Ink.smoke,
        Theme.Ink.deep, Theme.Ink.emberDeep, Theme.Ink.deep,
      ],
      smoothsColors: true)
  }
}

#Preview {
  AmbientBackground()
}
