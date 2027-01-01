import SwiftUI
import WhispCore

extension MediaKind {
  var receiptInk: Color {
    switch self {
    case .photo:
      Color(light: 0xD11347, dark: 0xFF617C, increasedContrastLight: 0xA00938, increasedContrastDark: 0xFFA0B3)
    case .video:
      Color(light: 0x8D27D0, dark: 0xC17AFF, increasedContrastLight: 0x6F189C, increasedContrastDark: 0xD0A3FF)
    }
  }
}

enum ReceiptGlyph: View, Equatable {
  case sent(opened: Bool, kind: MediaKind? = nil)
  case received(unread: Bool, kind: MediaKind? = nil)

  init(_ entry: FriendHistoryEntry) {
    let opened = entry.openedAt != nil
    self = entry.sentByMe ? .sent(opened: opened, kind: entry.mediaKind) : .received(unread: !opened, kind: entry.mediaKind)
  }

  private static let arrow = Path { path in
    path.move(to: CGPoint(x: 4.1, y: 4.9))
    path.addQuadCurve(to: CGPoint(x: 6, y: 3.2), control: CGPoint(x: 3.1, y: 2.1))
    path.addLine(to: CGPoint(x: 24, y: 12.65))
    path.addQuadCurve(to: CGPoint(x: 24, y: 15.35), control: CGPoint(x: 26.5, y: 14))
    path.addLine(to: CGPoint(x: 6, y: 24.8))
    path.addQuadCurve(to: CGPoint(x: 4.1, y: 23.1), control: CGPoint(x: 3.1, y: 25.9))
    path.addLine(to: CGPoint(x: 8.2, y: 15.2))
    path.addQuadCurve(to: CGPoint(x: 8.2, y: 12.8), control: CGPoint(x: 8.8, y: 14))
    path.closeSubpath()
  }

  private static let diamond = Path { path in
    path.move(to: CGPoint(x: 14, y: 2.1))
    path.addQuadCurve(to: CGPoint(x: 17.75, y: 3.9), control: CGPoint(x: 15.95, y: 2.1))
    path.addLine(to: CGPoint(x: 24.1, y: 10.25))
    path.addQuadCurve(to: CGPoint(x: 24.1, y: 17.75), control: CGPoint(x: 27.85, y: 14))
    path.addLine(to: CGPoint(x: 17.75, y: 24.1))
    path.addQuadCurve(to: CGPoint(x: 10.25, y: 24.1), control: CGPoint(x: 14, y: 27.85))
    path.addLine(to: CGPoint(x: 3.9, y: 17.75))
    path.addQuadCurve(to: CGPoint(x: 3.9, y: 10.25), control: CGPoint(x: 0.15, y: 14))
    path.addLine(to: CGPoint(x: 10.25, y: 3.9))
    path.addQuadCurve(to: CGPoint(x: 14, y: 2.1), control: CGPoint(x: 12.05, y: 2.1))
    path.closeSubpath()
  }

  var body: some View {
    Group {
      switch self {
      case .sent(let opened, let kind):
        direction(Self.arrow, filled: !opened).foregroundStyle(kind?.receiptInk ?? Theme.signal)
      case .received(let unread, let kind):
        direction(Self.diamond, filled: unread).foregroundStyle(kind?.receiptInk ?? Theme.signal)
      }
    }
    .accessibilityHidden(true)
  }

  private func direction(_ path: Path, filled: Bool) -> some View {
    Canvas { context, size in
      context.scaleBy(x: size.width / 28, y: size.height / 28)
      if filled { context.fill(path, with: .foreground) }
      context.stroke(path, with: .foreground, style: StrokeStyle(lineWidth: 2.85, lineJoin: .round))
    }
  }
}

struct StatusGlyph: View {
  let status: FriendStatus
  @Environment(\.isStill) private var isStill
  @ScaledMetric(relativeTo: .subheadline) private var size: CGFloat = 18

  var body: some View {
    Group {
      if let receipt = status.receipt {
        receipt.frame(width: size, height: size)
          .alignmentGuide(.firstTextBaseline) { $0.height * 0.82 }
      } else if let symbol = status.symbol {
        Image(systemName: symbol.name)
          .foregroundStyle(symbol.tint)
          .symbolEffect(.variableColor.iterative, isActive: status == .sending(.uploading) && !isStill)
      }
    }
    .imageScale(.small)
    .fontWeight(.semibold)
    .accessibilityHidden(true)
  }
}

@MainActor extension FriendStatus {
  var receipt: ReceiptGlyph? {
    switch self {
    case .sent(_, _, _, true), .received(_, _, false, true): nil
    case .sent(let kind, _, let opened, false): .sent(opened: opened, kind: kind)
    case .received(let kind, _, let unread, _): .received(unread: unread, kind: kind)
    default: nil
    }
  }

  fileprivate var symbol: (name: String, tint: Color)? {
    switch self {
    case .sent(let kind, _, _, true), .received(let kind, _, false, true):
      ("arrow.counterclockwise", kind?.receiptInk ?? Theme.signal)
    case .sent, .received, .idle: nil
    case .sending(.uploading): ("arrow.up.circle.dotted", Theme.primary)
    case .sending(.blocked): ("pause.circle", Theme.ash)
    case .sending: ("arrow.up.circle.dotted", Theme.ash)
    case .failed, .notDelivered: ("exclamationmark.circle.fill", .red)
    case .needsUpdate: ("arrow.down.circle", Theme.ash)
    }
  }

  var textStyle: Color {
    switch self {
    case .received(let kind, _, true, _): kind?.receiptInk ?? Theme.signalInk
    case .failed, .notDelivered: .red
    default: Theme.ash
    }
  }

  var isEmphasized: Bool {
    switch self {
    case .received(_, _, true, _), .failed, .notDelivered: true
    default: false
    }
  }

  var line: some View { line(unreadCount: 1) }

  func line(unreadCount: UInt32) -> some View {
    ViewThatFits(in: .horizontal) {
      sentence(count: unreadCount, compact: false).fixedSize()
      sentence(count: unreadCount, compact: true).fixedSize()
      sentence(count: unreadCount, compact: false).fixedSize(horizontal: false, vertical: true)
    }
  }

  private func sentence(count: UInt32, compact: Bool) -> Text {
    let label = Text(text(unreadCount: count)).fontWeight(isEmphasized ? .semibold : .regular).foregroundStyle(textStyle)
    guard let date else { return label }
    let time = RelativeTime.short(date)
    let display = compact && time.hasSuffix(" ago") ? String(time.dropLast(4)) : time
    return Text("\(label) \(Text("· \(display)").foregroundStyle(Theme.ash))")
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
