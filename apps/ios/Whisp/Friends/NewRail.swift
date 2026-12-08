import SwiftUI
import WhispCore

/// Someone (or a group) with whisps waiting, for the New rail.
struct RailEntry: Identifiable, Equatable {
  enum Target: Equatable {
    case person(Person)
    case group([Person])
  }

  let id: String
  let name: String
  /// Unread whisps; 0 while the rail is held after viewing them.
  var count: Int
  let kind: MediaKind?
  let at: Date
  let target: Target

  var shortName: String {
    if case .group = target { return name }
    return name.split(separator: " ").first.map(String.init) ?? name
  }

  var ring: RingState {
    count > 0 ? RingState(ring: .unread(kind, count: count), badge: .count(count, kind)) : .none
  }

  /// The ring alone, where the count is spelled out beside it.
  var bareRing: RingState {
    count > 0 ? RingState(ring: .unread(kind, count: count)) : .none
  }

  /// "1 new whisp", or "2 new videos" when the newest is a video.
  var countText: String {
    let noun = kind == .video ? "video" : "whisp"
    return count == 1 ? "1 new \(noun)" : "\(count) new \(noun)s"
  }

  var accessibilityLabel: String { "\(name), \(countText)" }

  /// Who a reply from the rail goes to.
  var replyTarget: SendTarget {
    if case .group = target { return .group(id) }
    return .friends([id])
  }
}

/// A horizontal rail of ringed faces under its "New" header. Items stagger
/// in when the rail is first shown, scale out once viewed, and the rest
/// close the gap.
///
/// The entrance runs on a clock started when the rail's cell is first
/// committed in a window (`OnScreenSince`), not when SwiftUI builds the rail
/// and not from `task` / `onAppear`, which a list cell on iPad can get late.
/// A first Friends render on the simulator spends about a second laying out
/// the list (mostly the Swift runtime's first conformance lookups for each
/// view type), so a clock started at creation had played the stagger before
/// the cell was drawn. The header is part of the row, in with the first face.
struct NewRail: View {
  let entries: [RailEntry]
  let open: (RailEntry) -> Void
  @Environment(\.isStill) private var isStill
  /// When the rail was first on screen; `nil` until then.
  @State private var onScreenSince: Date?
  @State private var settled = false

  /// Item metrics, shared with the loading placeholders.
  static let spacing: CGFloat = 4
  static let margin: CGFloat = 12
  static let itemWidth: CGFloat = 80
  static let diameter: CGFloat = 64
  /// The ring's frame around a `diameter` avatar.
  static let ringFrame: CGFloat = diameter + 11

  /// Seconds from the rail's first frame on screen to the last face settling.
  static let entranceDuration: Double = 0.4 + 6 * stagger + 0.2
  private static let stagger: Double = 0.04

  /// How far item `index` is into its entrance `elapsed` seconds after the
  /// rail was first on screen: 0 hidden, 1 in place (a bouncy spring, so it may
  /// overshoot). The header is index 0, with the first face.
  static func entrance(_ elapsed: TimeInterval, index: Int) -> Double {
    let t = elapsed - Double(min(index, 6)) * stagger
    guard t > 0 else { return 0 }
    guard t < 0.4 + 0.2 else { return 1 }
    return Spring.bouncy(duration: 0.4).value(fromValue: 0.0, toValue: 1.0, initialVelocity: 0.0, time: t)
  }

  /// Seconds into the entrance at `date`: none until the rail is on screen.
  nonisolated static func elapsed(at date: Date, onScreenSince: Date?) -> TimeInterval {
    onScreenSince.map { max(0, date.timeIntervalSince($0)) } ?? 0
  }

  var body: some View {
    TimelineView(.animation(paused: isStill || settled)) { context in
      let elapsed = isStill || settled ? .infinity : Self.elapsed(at: context.date, onScreenSince: onScreenSince)
      VStack(alignment: .leading, spacing: 0) {
        Header().opacity(min(1, Self.entrance(elapsed, index: 0)))
        faces(elapsed)
      }
    }
    .background {
      OnScreenSince { date in
        if onScreenSince == nil { onScreenSince = date }
      }
    }
    .task(id: onScreenSince) {
      guard let onScreenSince else { return }
      let remaining = Self.entranceDuration + onScreenSince.timeIntervalSinceNow
      do { try await Task.sleep(for: .seconds(max(0, remaining))) } catch { return }
      settled = true
    }
  }

  private func faces(_ elapsed: TimeInterval) -> some View {
    ScrollView(.horizontal) {
      LazyHStack(spacing: Self.spacing) {
        ForEach(Array(entries.enumerated()), id: \.element.id) { index, entry in
          let entrance = Self.entrance(elapsed, index: index)
          Button { open(entry) } label: { RailItem(entry: entry) }
            .buttonStyle(RailButtonStyle())
            .offset(y: 12 * (1 - entrance))
            .opacity(min(1, entrance))
            .transition(.scale(scale: 0.6).combined(with: .opacity))
            .accessibilityLabel(entry.accessibilityLabel)
            .accessibilityHint("Opens the whisps. Each can be viewed once.")
        }
      }
      .scrollTargetLayout()
      .padding(.vertical, 6)
    }
    .contentMargins(.horizontal, Self.margin, for: .scrollContent)
    .scrollTargetBehavior(.viewAligned)
    .scrollIndicators(.hidden)
    .scrollClipDisabled()
    .animation(isStill ? .easeInOut(duration: 0.2) : .snappy, value: entries.map(\.id))
  }

  /// "New", set like the list's section headers.
  struct Header: View {
    var body: some View {
      Text("New")
        .font(.subheadline.weight(.semibold))
        .foregroundStyle(.secondary)
        // Where a section header would sit, so nothing moves.
        .padding(.leading, 16)
        .padding(.top, 12)
        .padding(.bottom, 11)
        .accessibilityAddTraits(.isHeader)
    }
  }
}

/// Reports, once, when this view is first committed in a window: the
/// moment it can first be seen.
private struct OnScreenSince: UIViewRepresentable {
  let action: (Date) -> Void

  func makeUIView(context: Context) -> Probe {
    let view = Probe()
    view.isUserInteractionEnabled = false
    view.isAccessibilityElement = false
    return view
  }

  func updateUIView(_ view: Probe, context: Context) {
    view.action = action
  }

  final class Probe: UIView {
    var action: ((Date) -> Void)?
    private var reported = false

    override func didMoveToWindow() {
      super.didMoveToWindow()
      guard window != nil, !reported else { return }
      reported = true
      // After the commit that adds this view, so the clock starts with the
      // first frame that shows it.
      CATransaction.begin()
      CATransaction.setCompletionBlock { [weak self] in
        self?.action?(.now)
      }
      CATransaction.commit()
    }
  }
}

private struct RailItem: View {
  let entry: RailEntry

  var body: some View {
    VStack(spacing: 6) {
      avatar
        .viewerSource("rail-\(entry.id)", cornerRadius: 36)
      Text(entry.shortName)
        .font(.caption.weight(.semibold))
        .lineLimit(1)
        .foregroundStyle(entry.count > 0 ? .primary : .secondary)
    }
    .frame(width: NewRail.itemWidth)
    .contentShape(.rect)
  }

  @ViewBuilder
  private var avatar: some View {
    switch entry.target {
    case .person(let person):
      EmberRing(person, diameter: NewRail.diameter, state: entry.ring, surface: Color(.systemGroupedBackground))
    case .group(let members):
      // Three faces at most when a count badge sits in the corner, so the
      // badge never covers a fourth face.
      EmberRing(state: entry.ring, diameter: NewRail.diameter, surface: Color(.systemGroupedBackground)) {
        GroupAvatar(
          members: members, size: NewRail.diameter, surface: Color(.systemGroupedBackground),
          reservesBadgeCorner: entry.count > 0, ringed: true)
      }
    }
  }
}

/// The rail at accessibility text sizes: full-width rows.
struct RailRow: View {
  let entry: RailEntry

  var body: some View {
    VStack(alignment: .leading, spacing: 6) {
      RailAvatar(entry: entry, diameter: 52)
        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
      Text(entry.name).font(.body.weight(.bold))
      Text(entry.countText)
        .font(.subheadline.weight(.semibold))
        .foregroundStyle(entry.kind == .video ? Theme.videoInk : Theme.signalInk)
    }
    .padding(.vertical, 6)
    .frame(maxWidth: .infinity, alignment: .leading)
    .contentShape(.rect)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(entry.accessibilityLabel)
    .accessibilityAddTraits(.isButton)
    .accessibilityHint("Opens the whisps. Each can be viewed once.")
  }
}

private struct RailAvatar: View {
  let entry: RailEntry
  let diameter: CGFloat

  var body: some View {
    switch entry.target {
    case .person(let person):
      EmberRing(person, diameter: diameter, state: entry.bareRing).viewerSource("rail-\(entry.id)", cornerRadius: 30)
    case .group(let members):
      EmberRing(state: entry.bareRing, diameter: diameter) { GroupAvatar(members: members, size: diameter, ringed: true) }
        .viewerSource("rail-\(entry.id)", cornerRadius: 30)
    }
  }
}

/// A press squish for rail faces.
private struct RailButtonStyle: ButtonStyle {
  @Environment(\.accessibilityReduceMotion) private var reduceMotion

  func makeBody(configuration: Configuration) -> some View {
    configuration.label
      .scaleEffect(configuration.isPressed && !reduceMotion ? 0.92 : 1)
      .animation(.snappy(duration: 0.2), value: configuration.isPressed)
  }
}
