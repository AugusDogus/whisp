import SwiftUI
import WhispCore

/// What an avatar's ring and corner badge say (design.md 3.2). One ring per
/// avatar, and one corner badge picked by priority: failed, needs update,
/// paused, then the count.
struct RingState: Equatable {
  enum Ring: Equatable {
    case none
    /// Rotating accent gradient (photo and video alike) with a halo that grows with `count`.
    case unread(MediaKind?, count: Int)
    /// A short primary arc spinning on an ash track.
    case sending
    /// The ash track alone.
    case paused
    /// Solid red, shaking once when it appears.
    case failed
    /// A thin static primary outline: sent and not opened yet.
    case sent
    /// A solid primary ring: chosen in the send sheet.
    case selected
  }

  enum Badge: Equatable {
    case failed, needsUpdate, paused, selected
    case count(Int, MediaKind?)
  }

  var ring: Ring = .none
  var badge: Badge?
  /// Needs to update whisp: the avatar is desaturated and faded.
  var isDimmed = false

  static let none = RingState()

  /// A friend's ring from their unread count and latest activity.
  init(_ status: FriendStatus, unreadCount: Int, unreadKind: MediaKind? = nil, showsCount: Bool = false) {
    if unreadCount > 0 {
      ring = .unread(unreadKind ?? status.mediaKind, count: unreadCount)
    } else {
      switch status {
      case .sending(.blocked): ring = .paused
      case .sending: ring = .sending
      case .failed, .notDelivered: ring = .failed
      case .sent(_, _, false): ring = .sent
      case .received(let kind, _, true): ring = .unread(kind, count: 1)
      case .needsUpdate, .sent, .received, .idle: ring = .none
      }
    }
    switch status {
    case .failed, .notDelivered: badge = .failed
    case .needsUpdate:
      badge = .needsUpdate
      isDimmed = true
    case .sending(.blocked): badge = .paused
    default: badge = showsCount && unreadCount > 0 ? .count(unreadCount, unreadKind ?? status.mediaKind) : nil
    }
  }

  init(ring: Ring = .none, badge: Badge? = nil, isDimmed: Bool = false) {
    self.ring = ring
    self.badge = badge
    self.isDimmed = isDimmed
  }

  var isUnread: Bool {
    if case .unread = ring { true } else { false }
  }
}

/// Wraps an avatar of `diameter` in its state ring. The frame always
/// reserves the ring's room, so rows never jump when a ring comes or goes.
/// Decorative: the row or rail item owns the accessibility label.
struct EmberRing<Content: View>: View {
  let state: RingState
  let diameter: CGFloat
  /// Fills the cut-out around the corner badge (the surface behind the avatar).
  var surface: Color = Color(.secondarySystemGroupedBackground)
  /// Fades and desaturates `content` when the state is dimmed. Off when the
  /// content dims itself (an `Avatar` keeps its initials legible).
  var dimsContent = true
  @ViewBuilder var content: Content

  @Environment(\.isStill) private var isStill
  @Environment(\.colorSchemeContrast) private var contrast
  @Environment(\.colorScheme) private var colorScheme
  @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
  @State private var shakes = 0

  private var stroke: CGFloat { contrast == .increased ? 4 : (diameter < 40 ? 2 : 3) }
  private var gap: CGFloat { diameter < 40 ? 1.5 : 2.5 }
  private var outer: CGFloat { diameter + 2 * (gap + stroke) }

  var body: some View {
    ZStack {
      content
        .frame(width: diameter, height: diameter)
        .saturation(state.isDimmed && dimsContent ? 0 : 1)
        .opacity(state.isDimmed && dimsContent ? 0.55 : 1)
      ring
        .frame(width: outer, height: outer)
      if let badge = state.badge {
        let corner = CornerBadge(badge: badge, diameter: diameter, surface: surface)
          .transition(.scale(scale: 0.4).combined(with: .opacity))
        if case .count = badge {
          corner.frame(width: outer, height: outer, alignment: .topTrailing)
        } else {
          // Sending reserves the upper corner for its recipient count.
          corner.offset(x: diameter * 0.36, y: diameter * 0.36)
        }
      }
    }
    .frame(width: outer, height: outer)
    .keyframeAnimator(initialValue: CGFloat.zero, trigger: shakes) { view, x in
      view.offset(x: x)
    } keyframes: { _ in
      KeyframeTrack {
        for value: CGFloat in [4, -4, 4, -4, 4, -4, 0] {
          LinearKeyframe(value, duration: 0.05)
        }
      }
    }
    // One shake when a send fails while this avatar is on screen; never when
    // an already-failed row scrolls back into view.
    .onChange(of: state.ring) { old, ring in if ring == .failed, old != .failed, !isStill { shakes += 1 } }
    .accessibilityHidden(true)
  }

  @ViewBuilder
  private var ring: some View {
    switch state.ring {
    case .none:
      Color.clear
    case .unread(_, let count):
      let colors = UnreadAccent.colors
      let weight = UnreadWeight(
        count: count, diameter: diameter, dark: colorScheme == .dark, increasedContrast: contrast == .increased)
      let halo = reduceTransparency ? 0 : weight.halo
      let haloRadius = diameter < 40 ? CGFloat(4) : CGFloat(10)
      let staticGradient = AngularGradient(colors: [colors.0, colors.1, colors.0], center: .center)
      AmbientClock { t in
        let turn = t / Motion.ringPeriod * 2 * .pi
        let breath = isStill ? 1 : 0.8 + 0.2 * sin(t / Motion.breathePeriod * 2 * .pi)
        Circle()
          .strokeBorder(staticGradient, lineWidth: weight.stroke)
          .rotationEffect(.radians(turn))
          .background {
            if halo > 0 {
              // Animate opacity over a fixed blur. A filled disc would tint the photo.
              Circle()
                .strokeBorder(colors.0, lineWidth: weight.stroke)
                .blur(radius: haloRadius)
                .opacity(halo * breath)
            }
          }
      }
    case .selected:
      Circle().strokeBorder(Theme.primary, lineWidth: stroke)
    case .sending:
      ZStack {
        Circle().strokeBorder(Theme.ash.opacity(0.2), lineWidth: stroke)
        AmbientClock { t in
          Circle()
            .inset(by: stroke / 2)
            .trim(from: 0, to: 0.28)
            .stroke(Theme.primary, style: StrokeStyle(lineWidth: stroke, lineCap: .round))
            .rotationEffect(.radians(isStill ? -.pi / 2 : t / 1.1 * 2 * .pi))
        }
      }
    case .paused:
      Circle().strokeBorder(Theme.ash.opacity(0.45), lineWidth: stroke)
    case .failed:
      Circle().strokeBorder(Color.red, lineWidth: stroke)
    case .sent:
      Circle().inset(by: stroke - 1.5).strokeBorder(Theme.primary, lineWidth: 1.5)
    }
  }

}

/// The unread ring's gradient stops: the accent and its sheen, for photos and
/// videos alike (the play glyph tells a video apart).
@MainActor enum UnreadAccent {
  static var colors: (Color, Color) { (Theme.signal, Theme.signalLight) }
}

/// How much accent an unread ring spends (design.md 3.2). The accent reads
/// louder on black than on white, so dark gets a thinner ring and a faint
/// halo; the ring, its turn and the count badge keep unread obvious. Increased
/// contrast draws a 4 pt ring in both.
struct UnreadWeight: Equatable {
  let stroke: CGFloat
  /// The halo's peak opacity at full breath.
  let halo: Double

  init(count: Int, diameter: CGFloat, dark: Bool, increasedContrast: Bool) {
    let small = diameter < 40
    stroke = increasedContrast ? 4 : small ? 2 : dark ? 2.5 : 3
    let intensity = count >= 3 ? 1.0 : count == 2 ? 0.75 : 0.5
    halo = intensity * (dark ? 0.15 : 0.45)
  }
}

extension EmberRing where Content == Avatar {
  init(_ person: Person, diameter: CGFloat, state: RingState, surface: Color = Color(.secondarySystemGroupedBackground)) {
    self.init(state: state, diameter: diameter, surface: surface, dimsContent: false) {
      Avatar(person, size: diameter, isDimmed: state.isDimmed)
    }
  }
}

/// The single corner badge on a ringed avatar.
private struct CornerBadge: View {
  let badge: RingState.Badge
  let diameter: CGFloat
  let surface: Color

  private var side: CGFloat { max(18, diameter * 0.36) }

  var body: some View {
    Group {
      switch badge {
      case .count(let count, _):
        CountBadge(count: count)
      case .failed:
        glyph("exclamationmark", fill: .red, ink: .white)
      case .needsUpdate:
        glyph("arrow.down", fill: Color(.systemGray), ink: .white)
      case .paused:
        glyph("pause.fill", fill: Theme.ash, ink: .white)
      case .selected:
        glyph("checkmark", fill: Theme.primary, ink: Theme.onPrimary)
      }
    }
    .padding(2)
    .background(surface, in: .capsule)
    .dynamicTypeSize(...DynamicTypeSize.xLarge)
  }

  private func glyph(_ name: String, fill: Color, ink: Color) -> some View {
    Image(systemName: name)
      .font(.system(size: side * 0.5, weight: .heavy))
      .foregroundStyle(ink)
      .frame(width: side, height: side)
      .background(fill, in: .circle)
  }
}

/// Unread count capsule: the accent with white digits (4.84:1), for photos
/// and videos alike.
struct CountBadge: View {
  let count: Int

  var body: some View {
    Text("\(count)")
      .font(.number(.caption))
      .contentTransition(.numericText(value: Double(count)))
      .foregroundStyle(.white)
      .padding(.horizontal, 6)
      .frame(minWidth: 20, minHeight: 20)
      .background(Theme.signal, in: .capsule)
      .accessibilityHidden(true)
  }
}

#Preview("Rings") {
  let maya = Person(id: "maya", name: "Maya Chen", imageURL: nil)
  VStack(spacing: 20) {
    HStack(spacing: 16) {
      EmberRing(maya, diameter: 52, state: RingState(ring: .unread(.photo, count: 3), badge: .count(3, .photo)))
      EmberRing(maya, diameter: 52, state: RingState(ring: .unread(.video, count: 1)))
      EmberRing(maya, diameter: 52, state: RingState(ring: .sending))
      EmberRing(maya, diameter: 52, state: RingState(ring: .paused, badge: .paused))
    }
    HStack(spacing: 16) {
      EmberRing(maya, diameter: 52, state: RingState(ring: .failed, badge: .failed))
      EmberRing(maya, diameter: 52, state: RingState(ring: .sent))
      EmberRing(maya, diameter: 52, state: RingState(badge: .needsUpdate, isDimmed: true))
      EmberRing(maya, diameter: 52, state: RingState(ring: .selected, badge: .selected))
    }
  }
  .padding()
}
