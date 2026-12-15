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
    var newestDirect: [String: InboxItem] = [:]
    newestDirect.reserveCapacity(min(inbox.count, 32))
    var known = Set<String>()
    known.reserveCapacity(friends.count)
    for friend in friends { known.insert(friend.id) }

    var strangerSummary: [String: (count: Int, latest: InboxItem, name: String?)] = [:]
    for item in inbox {
      if item.groupId == nil {
        if let existing = newestDirect[item.senderId] {
          if item.receivedAt > existing.receivedAt { newestDirect[item.senderId] = item }
        } else {
          newestDirect[item.senderId] = item
        }
      }
      if !known.contains(item.senderId) {
        if var existing = strangerSummary[item.senderId] {
          existing.count += 1
          if item.receivedAt > existing.latest.receivedAt { existing.latest = item }
          if existing.name == nil { existing.name = item.senderName }
          strangerSummary[item.senderId] = existing
        } else {
          strangerSummary[item.senderId] = (1, item, item.senderName)
        }
      }
    }

    var rows: [Row] = []
    rows.reserveCapacity(friends.count + strangerSummary.count)
    // Preserve prior tie-breaking order: strangers sorted descending by senderId appear first.
    if !strangerSummary.isEmpty {
      for (senderId, info) in strangerSummary.sorted(by: { $0.key > $1.key }) {
        rows.append(
          Row(
            friend: Friend(
              id: senderId, name: info.name ?? "Someone", imageUrl: nil, streak: 0,
              unreadCount: UInt32(info.count),
              activity: .received(mediaKind: info.latest.mediaKind, at: info.latest.receivedAt, unread: true)),
            isFriend: false))
      }
    }
    for friend in friends {
      rows.append(Row(friend: friend.showingUnread(newestDirect[friend.id]), isFriend: true))
    }
    let trimmed = query.trimmingCharacters(in: .whitespaces)
    if !trimmed.isEmpty {
      rows = rows.filter { $0.friend.name.localizedStandardContains(trimmed) }
    }
    self.rows = Self.ordered(rows)
  }

  /// What waits for you first (newest first), then your own sends that are
  /// in flight or stuck, then everyone else by latest activity, then people
  /// with no activity by name. In-flight and stuck sends sort by name too
  /// (as on Android); the incoming order breaks any remaining tie.
  static func ordered(_ rows: [Row]) -> [Row] {
    func rank(_ row: Row) -> (tier: Int, date: Date) {
      let status = FriendStatus(row.friend)
      switch status {
      case .received(_, let at, true): return (0, at ?? .distantPast)
      case .sending, .failed, .notDelivered: return (1, .distantPast)
      case .needsUpdate where row.friend.activity != nil: return (1, .distantPast)
      case .sent(_, let at, _): return (2, at)
      case .received(_, let at, false): return (2, at ?? .distantPast)
      case .needsUpdate, .idle: return (3, .distantPast)
      }
    }
    return rows.enumerated()
      .map { (offset: $0.offset, row: $0.element, rank: rank($0.element)) }
      .sorted { a, b in
        if a.rank.tier != b.rank.tier { return a.rank.tier < b.rank.tier }
        if a.rank.date != b.rank.date { return a.rank.date > b.rank.date }
        if a.rank.tier == 1 || a.rank.tier == 3 {
          let order = a.row.friend.name.localizedStandardCompare(b.row.friend.name)
          if order != .orderedSame { return order == .orderedAscending }
        }
        return a.offset < b.offset
      }
      .map(\.row)
  }

  var isEmpty: Bool { rows.isEmpty }
}

/// Compact relative times, as in Expo `friendsTime.ts`: "Just now", "3m ago",
/// "2h ago", "1d ago", "2w ago", then a short date.
enum RelativeTime {
  static func short(_ date: Date, now: Date = AppClock.now) -> String {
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
  /// None of the friend's devices can open the last whisp, and nothing can
  /// share its key any more.
  case notDelivered
  /// The friend cannot receive whisps until they update whisp: a send skipped
  /// them, or they have no encryption device yet and nothing was exchanged.
  case needsUpdate
  case sent(MediaKind?, at: Date, opened: Bool)
  /// `at` is nil only when unread whisps are known by count but none is in
  /// the inbox yet.
  case received(MediaKind?, at: Date?, unread: Bool)
  case idle

  init(_ activity: FriendActivity?, encryptionReady: Bool = true) {
    switch activity {
    case .sending(_, let state)?: self = .sending(state)
    case .sendFailed(_, .recipientUpdateRequired)?: self = .needsUpdate
    case .sendFailed(_, .notDelivered)?: self = .notDelivered
    case .sendFailed?: self = .failed
    case .sent(let kind, let at, let opened)?: self = .sent(kind, at: at, opened: opened)
    case .received(let kind, let at, let unread)?: self = .received(kind, at: at, unread: unread)
    case nil: self = encryptionReady ? .idle : .needsUpdate
    }
  }

  /// Unread whisps win over the latest activity: someone whose whisps are
  /// waiting reads "New whisp", never "Sent" or "Opened" under a lit ring.
  /// Your own sends in flight or stuck keep their line (the count capsule and
  /// bold name still say something waits).
  init(_ friend: Friend) {
    let latest = FriendStatus(friend.activity, encryptionReady: friend.encryptionReady)
    switch latest {
    case _ where friend.unreadCount == 0, .received(_, _, true), .sending, .failed, .notDelivered: self = latest
    case .sent, .received, .needsUpdate, .idle: self = .received(nil, at: nil, unread: true)
    }
  }

  var text: String {
    switch self {
    case .sending(.uploading), .sending(.delivering): "Sending…"
    case .sending(.retrying): "Waiting to retry…"
    case .sending(.blocked): "Send paused · Tap to retry"
    case .failed: "Failed to send"
    case .notDelivered: "Not delivered"
    case .needsUpdate: "Needs to update whisp"
    case .sent(_, _, let opened): opened ? "Opened" : "Sent"
    case .received(let kind, _, let unread): unread ? (kind == .video ? "New video" : "New whisp") : "Received"
    case .idle: "Tap to send a whisp"
    }
  }

  /// A paused send the friends list can retry in place.
  var isPaused: Bool { self == .sending(.blocked) }

  var mediaKind: MediaKind? {
    switch self {
    case .sent(let kind, _, _), .received(let kind, _, _): kind
    case .sending, .failed, .notDelivered, .needsUpdate, .idle: nil
    }
  }

  var date: Date? {
    switch self {
    case .sent(_, let at, _): at
    case .received(_, let at, _): at
    case .sending, .failed, .notDelivered, .needsUpdate, .idle: nil
    }
  }
}

extension Friend {
  /// This friend with their newest unread direct whisp as the latest
  /// activity, unless that already says so or a send of yours is in flight
  /// or stuck (`FriendStatus.init(_:)` decides which line wins).
  func showingUnread(_ newest: InboxItem?) -> Friend {
    guard unreadCount > 0, let newest, case .received(nil, nil, true) = FriendStatus(self) else { return self }
    var friend = self
    friend.activity = .received(mediaKind: newest.mediaKind, at: newest.receivedAt, unread: true)
    return friend
  }
}
