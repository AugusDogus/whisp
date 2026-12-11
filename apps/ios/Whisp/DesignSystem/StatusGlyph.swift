import SwiftUI
import WhispCore

/// The status grammar (design.md 3.1): filled and accent means unseen, hollow
/// and ash means seen. The glyph's shape differs, not just its color.
struct StatusGlyph: View {
  let status: FriendStatus
  @Environment(\.isStill) private var isStill

  var body: some View {
    Group {
      switch status {
      case .received(let kind, _, true):
        Image(systemName: kind == .video ? "play.square.fill" : "square.fill").foregroundStyle(kind.fill)
      case .received(_, _, false):
        Image(systemName: "square").foregroundStyle(Theme.ash)
      case .sent(_, _, false):
        Image(systemName: "paperplane.fill").foregroundStyle(Theme.primary)
      case .sent(_, _, true):
        Image(systemName: "paperplane").foregroundStyle(Theme.ash)
      case .sending(.uploading):
        Image(systemName: "arrow.up.circle.dotted")
          .foregroundStyle(Theme.primary)
          .symbolEffect(.variableColor.iterative, isActive: !isStill)
      case .sending(.retrying), .sending(.delivering):
        Image(systemName: "arrow.up.circle.dotted").foregroundStyle(Theme.ash)
      case .sending(.blocked):
        Image(systemName: "pause.circle").foregroundStyle(Theme.ash)
      case .failed, .notDelivered:
        Image(systemName: "exclamationmark.circle.fill").foregroundStyle(.red)
      case .needsUpdate:
        Image(systemName: "arrow.down.circle").foregroundStyle(Theme.ash)
      case .idle:
        EmptyView()
      }
    }
    .imageScale(.small)
    .fontWeight(.semibold)
    .accessibilityHidden(true)
  }
}

@MainActor extension FriendStatus {
  /// The glyph's symbol and tint, for drawing it inside text (at accessibility
  /// sizes it sits inline with the first line instead of hanging beside it).
  var glyph: (name: String, tint: Color)? {
    switch self {
    case .received(let kind, _, true): (kind == .video ? "play.square.fill" : "square.fill", kind.fill)
    case .received(_, _, false): ("square", Theme.ash)
    case .sent(_, _, false): ("paperplane.fill", Theme.primary)
    case .sent(_, _, true): ("paperplane", Theme.ash)
    case .sending(.uploading): ("arrow.up.circle.dotted", Theme.primary)
    case .sending: (self == .sending(.blocked) ? "pause.circle" : "arrow.up.circle.dotted", Theme.ash)
    case .failed, .notDelivered: ("exclamationmark.circle.fill", .red)
    case .needsUpdate: ("arrow.down.circle", Theme.ash)
    case .idle: nil
    }
  }

  /// The glyph and the sentence as one `Text`, the glyph leading the first line.
  var inlineLine: Text {
    guard let glyph else { return line }
    let symbol = Text(Image(systemName: glyph.name)).foregroundStyle(glyph.tint).fontWeight(.semibold)
    return Text("\(symbol) \(line)")
  }

  /// The status sentence's style: unseen in accent ink (photo and video
  /// alike), failures in red, everything seen or waiting in ash.
  var textStyle: Color {
    switch self {
    case .received(_, _, true): Theme.signalInk
    case .failed, .notDelivered: .red
    default: Theme.ash
    }
  }

  var isEmphasized: Bool {
    switch self {
    case .received(_, _, true), .failed, .notDelivered: true
    default: false
    }
  }

  /// One `Text`, so it wraps as a sentence at large sizes.
  var line: Text {
    let label = Text(text).fontWeight(isEmphasized ? .semibold : .regular).foregroundStyle(textStyle)
    guard let date else { return label }
    return Text("\(label) \(Text("· \(RelativeTime.short(date))").foregroundStyle(Theme.ash))")
  }
}

extension MediaKind? {
  /// Ring and glyph fill: the accent, for photos and videos alike (the glyph's
  /// shape tells them apart). Decorative, never text (text uses
  /// `Theme.signalInk`).
  @MainActor var fill: Color {
    Theme.signal
  }
}

/// Flame and day count. At risk, the flame drains with the hours left and
/// breathes, with an hourglass in signal ink.
struct StreakBadge: View {
  let streak: UInt32
  let expiresAt: Date?
  @Environment(\.isStill) private var isStill

  init(friend: Friend) {
    streak = friend.streak
    expiresAt = friend.streakExpiresAt
  }

  var body: some View {
    HStack(spacing: 2) {
      if let expiresAt {
        let hoursLeft = max(0, expiresAt.timeIntervalSince(AppClock.now) / 3600)
        Image(systemName: "flame", variableValue: min(1, hoursLeft / 24))
          .symbolVariableValueMode(.draw)
          .foregroundStyle(Theme.primary)
          .symbolEffect(.breathe, isActive: !isStill)
        Text("\(streak)").font(.number(.subheadline))
        Image(systemName: "hourglass")
          .font(.caption2.weight(.bold))
          .foregroundStyle(Theme.signalInk)
      } else {
        Image(systemName: "flame.fill")
          .symbolColorRenderingMode(.gradient)
          .foregroundStyle(Theme.primary)
        Text("\(streak)").font(.number(.subheadline))
      }
    }
    .font(.subheadline.weight(.semibold))
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(expiresAt == nil ? "\(streak) day streak" : "\(streak) day streak, ending soon")
  }
}
