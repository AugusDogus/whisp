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

/// A horizontal rail of ringed faces. Items stagger in the first time it
/// appears, scale out once viewed, and the rest close the gap.
struct NewRail: View {
  let entries: [RailEntry]
  /// Set once the faces start to come in; the section header shows with them
  /// (`header(appeared:)`), never over an empty rail.
  @Binding var appeared: Bool
  let open: (RailEntry) -> Void
  @Environment(\.isStill) private var isStill

  /// Item metrics, shared with the loading placeholders.
  static let spacing: CGFloat = 4
  static let margin: CGFloat = 12
  static let itemWidth: CGFloat = 80
  static let diameter: CGFloat = 64
  /// The ring's frame around a `diameter` avatar.
  static let ringFrame: CGFloat = diameter + 11

  var body: some View {
    ScrollView(.horizontal) {
      LazyHStack(spacing: Self.spacing) {
        ForEach(Array(entries.enumerated()), id: \.element.id) { index, entry in
          Button { open(entry) } label: { RailItem(entry: entry) }
            .buttonStyle(RailButtonStyle())
            .offset(y: appeared || isStill ? 0 : 12)
            .opacity(appeared || isStill ? 1 : 0)
            .animation(Motion.rail(isStill, index: index), value: appeared)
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
    .task { appeared = true }
  }

  /// The rail's "New" header, in with the first face.
  static func header(appeared: Bool, isStill: Bool) -> some View {
    Text("New")
      .opacity(appeared || isStill ? 1 : 0)
      .animation(Motion.rail(isStill), value: appeared)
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
        .foregroundStyle(entry.kind == .video ? Theme.videoInk : Theme.emberInk)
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
