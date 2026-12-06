import Foundation
import SwiftUI
import WhispCore

/// The friends list content: core rows (already merged with the inbox and
/// outbox by the core) plus anyone with unread whisps who isn't a friend.
struct FriendRows: Equatable, Sendable {
  struct Row: Identifiable, Equatable, Sendable {
    let friend: Friend
    /// False for a sender who is not (or no longer) in the friends list.
    let isFriend: Bool
    var id: String { friend.id }
  }

  let rows: [Row]

  init(friends: [Friend], inbox: [InboxItem], query: String = "") {
    var rows = friends.map { Row(friend: $0, isFriend: true) }
    let known = Set(friends.map(\.id))
    let strangers = Dictionary(grouping: inbox.filter { !known.contains($0.senderId) }, by: \.senderId)
    for (senderId, items) in strangers.sorted(by: { $0.key < $1.key }) {
      let latest = items.max { $0.receivedAt < $1.receivedAt }
      rows.insert(
        Row(
          friend: Friend(
            id: senderId, name: items.compactMap(\.senderName).first ?? "Someone", imageUrl: nil, streak: 0,
            unreadCount: UInt32(items.count),
            activity: latest.map { .received(mediaKind: $0.mediaKind, at: $0.receivedAt, unread: true) }),
          isFriend: false), at: 0)
    }
    let trimmed = query.trimmingCharacters(in: .whitespaces)
    if !trimmed.isEmpty {
      rows = rows.filter { $0.friend.name.localizedStandardContains(trimmed) }
    }
    self.rows = rows
  }

  var isEmpty: Bool { rows.isEmpty }
}

/// Compact relative times, as in Expo `friendsTime.ts`: "Just now", "3m ago",
/// "2h ago", "1d ago", "2w ago", then a short date.
enum RelativeTime {
  static func short(_ date: Date, now: Date = .now) -> String {
    let seconds = now.timeIntervalSince(date)
    let minutes = Int(seconds / 60)
    if seconds < 0 || minutes < 1 { return "Just now" }
    if minutes < 60 { return "\(minutes)m ago" }
    let hours = minutes / 60
    if hours < 24 { return "\(hours)h ago" }
    let days = hours / 24
    if days < 7 { return "\(days)d ago" }
    let weeks = days / 7
    if weeks < 5 { return "\(weeks)w ago" }
    return date.formatted(.dateTime.month(.abbreviated).day())
  }
}

/// Status line for a friend row, derived from the core's `FriendActivity`.
enum FriendStatus: Equatable {
  case sending(PendingSendState)
  case failed
  /// The friend cannot receive whisps until they update whisp: a send skipped
  /// them, or they have no encryption device yet and nothing was exchanged.
  case needsUpdate
  case sent(MediaKind?, at: Date, opened: Bool)
  case received(MediaKind?, at: Date, unread: Bool)
  case idle

  init(_ activity: FriendActivity?, encryptionReady: Bool = true) {
    switch activity {
    case .sending(_, let state)?: self = .sending(state)
    case .sendFailed(_, .recipientUpdateRequired)?: self = .needsUpdate
    case .sendFailed?: self = .failed
    case .sent(let kind, let at, let opened)?: self = .sent(kind, at: at, opened: opened)
    case .received(let kind, let at, let unread)?: self = .received(kind, at: at, unread: unread)
    case nil: self = encryptionReady ? .idle : .needsUpdate
    }
  }

  init(_ friend: Friend) {
    self.init(friend.activity, encryptionReady: friend.encryptionReady)
  }

  var text: String {
    switch self {
    case .sending(.uploading): "Sending…"
    case .sending(.retrying): "Waiting to retry…"
    case .sending(.blocked): "Send paused · Tap to retry"
    case .failed: "Failed to send"
    case .needsUpdate: "Needs to update whisp"
    case .sent(_, _, let opened): opened ? "Opened" : "Sent"
    case .received(let kind, _, let unread): unread ? (kind == .video ? "New video" : "New whisp") : "Received"
    case .idle: "Tap to send a whisp"
    }
  }

  /// A paused send the friends list can retry in place.
  var isPaused: Bool { self == .sending(.blocked) }

  var date: Date? {
    switch self {
    case .sent(_, let at, _), .received(_, let at, _): at
    case .sending, .failed, .needsUpdate, .idle: nil
    }
  }
}

extension MediaKind? {
  /// Photo statuses use the ember accent, videos purple (Expo `mediaKindColor`).
  var tint: Color {
    switch self {
    case .video?: Theme.video
    case .photo?: Theme.ember
    case nil: .secondary
    }
  }
}
