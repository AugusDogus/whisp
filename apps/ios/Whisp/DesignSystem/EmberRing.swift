import SwiftUI
import WhispCore

/// What an avatar's ring and corner badge say (design.md 3.2). One ring per
/// avatar, and one corner badge picked by priority: failed, needs update,
/// paused, then the count.
struct RingState: Equatable {
  enum Ring: Equatable {
    case none
    /// Rotating ember (or violet) gradient with a halo that grows with `count`.
    case unread(MediaKind?, count: Int)
    /// A short ember arc spinning on an ash track.
    case sending
    /// The ash track alone.
    case paused
    /// Solid red, shaking once when it appears.
    case failed
    /// A thin static ember outline: sent and not opened yet.
    case sent
    /// Static ember gradient: chosen in the send sheet.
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
      case .failed: ring = .failed
      case .sent(_, _, false): ring = .sent
      case .received(let kind, _, true): ring = .unread(kind, count: 1)
      case .needsUpdate, .sent, .received, .idle: ring = .none
      }
    }
    switch status {
    case .failed: badge = .failed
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
        CornerBadge(badge: badge, diameter: diameter, surface: surface)
          // On the ring at 45 degrees, inside the frame (zoom sources clip to it).
          .offset(x: diameter * 0.36, y: diameter * 0.36)
          .transition(.scale(scale: 0.4).combined(with: .opacity))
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
    case .unread(let kind, let count):
      let colors = Self.colors(kind)
      let halo = reduceTransparency ? 0 : 0.45 * (count >= 3 ? 1.0 : count == 2 ? 0.75 : 0.5)
      AmbientClock { t in
        let turn = t / Motion.ringPeriod * 2 * .pi
        let breath = isStill ? 1 : 0.8 + 0.2 * sin(t / Motion.breathePeriod * 2 * .pi)
        Circle()
          .strokeBorder(
            AngularGradient(colors: [colors.0, colors.1, colors.0], center: .center, angle: .radians(turn)),
            lineWidth: stroke)
          .shadow(color: colors.0.opacity(halo * breath), radius: diameter < 40 ? 4 : 10)
      }
    case .selected:
      let colors = Self.colors(.photo)
      Circle()
        .strokeBorder(
          AngularGradient(colors: [colors.0, colors.1, colors.0], center: .center, angle: .degrees(-60)),
          lineWidth: stroke)
        .shadow(color: Theme.ember.opacity(reduceTransparency ? 0 : 0.3), radius: 6)
    case .sending:
      ZStack {
        Circle().strokeBorder(Theme.ash.opacity(0.2), lineWidth: stroke)
        AmbientClock { t in
          Circle()
            .inset(by: stroke / 2)
            .trim(from: 0, to: 0.28)
            .stroke(Theme.ember, style: StrokeStyle(lineWidth: stroke, lineCap: .round))
            .rotationEffect(.radians(isStill ? -.pi / 2 : t / 1.1 * 2 * .pi))
        }
      }
    case .paused:
      Circle().strokeBorder(Theme.ash.opacity(0.45), lineWidth: stroke)
    case .failed:
      Circle().strokeBorder(Color.red, lineWidth: stroke)
    case .sent:
      Circle().inset(by: stroke - 1.5).strokeBorder(Theme.ember, lineWidth: 1.5)
    }
  }

  static func colors(_ kind: MediaKind?) -> (Color, Color) {
    kind == .video ? (Theme.video, Theme.videoLight) : (Theme.ember, Theme.flare)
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
      case .count(let count, let kind):
        CountBadge(count: count, kind: kind)
      case .failed:
        glyph("exclamationmark", fill: .red, ink: .white)
      case .needsUpdate:
        glyph("arrow.down", fill: Color(.systemGray), ink: .white)
      case .paused:
        glyph("pause.fill", fill: Theme.ash, ink: .white)
      case .selected:
        glyph("checkmark", fill: Theme.emberCTA, ink: .white)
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

/// Unread count capsule: ember with dark digits (never white on ember), or
/// deep violet with white digits for videos.
struct CountBadge: View {
  let count: Int
  var kind: MediaKind? = .photo

  var body: some View {
    Text("\(count)")
      .font(.number(.caption))
      .contentTransition(.numericText(value: Double(count)))
      .foregroundStyle(kind == .video ? Color.white : Theme.onEmber)
      .padding(.horizontal, 6)
      .frame(minWidth: 20, minHeight: 20)
      .background(kind == .video ? Theme.videoBadge : Theme.ember, in: .capsule)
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
