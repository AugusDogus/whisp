import SwiftUI
import WhispCore

/// Friends and History share the same 28-unit shapes and personal accent.
enum ReceiptGlyph: View, Equatable {
  case sent(opened: Bool, video: Bool)
  case received(unread: Bool, video: Bool)

  init(_ entry: FriendHistoryEntry) {
    let video = entry.mediaKind == .video
    self = entry.sentByMe ? .sent(opened: entry.openedAt != nil, video: video) : .received(unread: entry.openedAt == nil, video: video)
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

  private static let play = Path { path in
    path.move(to: CGPoint(x: 10.5, y: 9))
    path.addLine(to: CGPoint(x: 19.5, y: 14))
    path.addLine(to: CGPoint(x: 10.5, y: 19))
    path.closeSubpath()
  }

  private static let arrowPlay = Path { path in
    path.move(to: CGPoint(x: 11.6, y: 10))
    path.addLine(to: CGPoint(x: 18.8, y: 14))
    path.addLine(to: CGPoint(x: 11.6, y: 18))
    path.closeSubpath()
  }

  private static let videoArrow = Path { path in
    path.addPath(arrow)
    path.addPath(arrowPlay)
  }

  private static let videoDiamond = Path { path in
    path.addPath(diamond)
    path.addPath(play)
  }

  var body: some View {
    let ink = GraphicsContext.Shading.color(Theme.signal)
    Canvas { context, size in
      context.scaleBy(x: size.width / 28, y: size.height / 28)
      let outline = StrokeStyle(lineWidth: 2.85, lineJoin: .round)
      switch self {
      case .sent(let opened, let video):
        if !opened {
          context.fill(video ? Self.videoArrow : Self.arrow, with: ink, style: FillStyle(eoFill: true))
        } else if video {
          context.fill(Self.arrowPlay, with: ink)
        }
        context.stroke(Self.arrow, with: ink, style: outline)
      case .received(let unread, let video):
        if unread {
          context.fill(video ? Self.videoDiamond : Self.diamond, with: ink, style: FillStyle(eoFill: true))
        } else if video {
          context.fill(Self.play, with: ink)
        }
        context.stroke(Self.diamond, with: ink, style: outline)
      }
    }
    .accessibilityHidden(true)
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
    case .sent(let kind, _, let opened): .sent(opened: opened, video: kind == .video)
    case .received(let kind, _, let unread): .received(unread: unread, video: kind == .video)
    default: nil
    }
  }

  fileprivate var symbol: (name: String, tint: Color)? {
    switch self {
    case .sent, .received, .idle: nil
    case .sending(.uploading): ("arrow.up.circle.dotted", Theme.primary)
    case .sending(.blocked): ("pause.circle", Theme.ash)
    case .sending: ("arrow.up.circle.dotted", Theme.ash)
    case .failed, .notDelivered: ("exclamationmark.circle.fill", .red)
    case .needsUpdate: ("arrow.down.circle", Theme.ash)
    }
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
