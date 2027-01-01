import Foundation
import SwiftUI
import WhispCore

/// The friends list content: core rows (already merged with the inbox and
/// outbox by the core) plus anyone with unread whisps who isn't a friend.
struct FriendRows: Equatable, Sendable {
  /// Only name the media when every unread direct delivery is accounted for and agrees.
  struct DirectSummary: Hashable, Sendable {
    var newest: InboxItem
    var count = 1
    var name: String?
    var commonKind: MediaKind?

    init(_ item: InboxItem) {
      newest = item
      name = item.senderName
      commonKind = item.mediaKind
    }

    mutating func add(_ item: InboxItem) {
      count += 1
      if item.receivedAt > newest.receivedAt { newest = item }
      if name == nil { name = item.senderName }
      if item.mediaKind != commonKind { commonKind = nil }
    }
  }

  struct Row: Identifiable, Hashable, Sendable {
    let friend: Friend
    /// False for a sender who is not (or no longer) in the friends list.
    let isFriend: Bool
    var direct: DirectSummary?
    var id: String { friend.id }

    var status: FriendStatus {
      let latest = FriendStatus(friend)
      guard friend.unreadCount > 0 else { return latest }
      if let direct {
        let kind = direct.count == friend.unreadCount ? direct.commonKind : nil
        return .received(kind, at: direct.newest.receivedAt, unread: true, replayed: false)
      }
      if case .received(let kind, let at, true, _) = latest {
        return .received(friend.unreadCount == 1 ? kind : nil, at: at, unread: true, replayed: false)
      }
      return .received(nil, at: nil, unread: true, replayed: false)
    }
  }

  let rows: [Row]

  init(friends: [Friend], inbox: [InboxItem]) {
    var direct: [String: DirectSummary] = [:]
    direct.reserveCapacity(min(inbox.count, 32))
    for item in inbox where item.groupId == nil {
      if direct[item.senderId] == nil {
        direct[item.senderId] = DirectSummary(item)
      } else {
        direct[item.senderId]?.add(item)
      }
    }
    var rows = friends.map { friend in
      let summary = direct.removeValue(forKey: friend.id)
      return Row(friend: friend.showingUnread(summary?.newest), isFriend: true, direct: summary)
    }
    // Preserve prior tie-breaking order: strangers sorted descending by senderId appear first.
    let strangers = direct.sorted(by: { $0.key > $1.key }).map { senderId, info in
      Row(
        friend: Friend(
          id: senderId, name: info.name ?? "Someone", imageUrl: nil, streak: 0,
          unreadCount: UInt32(info.count),
          activity: .received(mediaKind: info.newest.mediaKind, at: info.newest.receivedAt, unread: true, replayed: false)),
        isFriend: false, direct: info)
    }
    rows.insert(contentsOf: strangers, at: 0)
    self.rows = Self.ordered(rows)
  }

  func matching(_ query: String) -> [Row] {
    query.isEmpty ? rows : rows.filter { $0.friend.name.localizedStandardContains(query) }
  }

  /// Sends in flight or stuck first, then everyone with activity strictly by
  /// latest exchange (sent or received, opened or unopened), then people with
  /// no activity by name. Opening a friend's whisp keeps them in place
  /// chronologically while the New rail at the top surfaces unread whisps.
  static func ordered(_ rows: [Row]) -> [Row] {
    func rank(_ row: Row) -> (tier: Int, date: Date) {
      let status = row.status
      switch status {
      case .sending, .failed, .notDelivered: return (0, .distantPast)
      case .needsUpdate where row.friend.activity != nil: return (0, .distantPast)
      case .sent(_, let at, _, _): return (1, at)
      case .received(_, let at, _, _): return (1, at ?? .distantPast)
      case .needsUpdate, .idle: return (2, .distantPast)
      }
    }
    return rows.enumerated()
      .map { (offset: $0.offset, row: $0.element, rank: rank($0.element)) }
      .sorted { a, b in
        if a.rank.tier != b.rank.tier { return a.rank.tier < b.rank.tier }
        if a.rank.date != b.rank.date { return a.rank.date > b.rank.date }
        if a.rank.tier == 0 || a.rank.tier == 2 {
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
  case sent(MediaKind?, at: Date, opened: Bool, replayed: Bool)
  /// `at` is nil only when unread whisps are known by count but none is in
  /// the inbox yet.
  case received(MediaKind?, at: Date?, unread: Bool, replayed: Bool)
  case idle

  init(_ activity: FriendActivity?, encryptionReady: Bool = true) {
    switch activity {
    case .sending(_, let state)?: self = .sending(state)
    case .sendFailed(_, .recipientUpdateRequired)?: self = .needsUpdate
    case .sendFailed(_, .notDelivered)?: self = .notDelivered
    case .sendFailed?: self = .failed
    case .sent(let kind, let at, let opened, let replayed)?:
      self = .sent(kind, at: at, opened: opened, replayed: replayed)
    case .received(let kind, let at, let unread, let replayed)?:
      self = .received(kind, at: at, unread: unread, replayed: replayed)
    case nil: self = encryptionReady ? .idle : .needsUpdate
    }
  }

  /// Preserve pending sends in the profile. The list uses Row.status to prioritize the open action.
  init(_ friend: Friend) {
    let latest = FriendStatus(friend.activity, encryptionReady: friend.encryptionReady)
    switch latest {
    case _ where friend.unreadCount == 0, .received(_, _, true, _), .sending, .failed, .notDelivered: self = latest
    case .sent, .received, .needsUpdate, .idle: self = .received(nil, at: nil, unread: true, replayed: false)
    }
  }

  var text: String { text(unreadCount: 1) }

  func text(unreadCount: UInt32) -> String {
    switch self {
    case .sending(.uploading), .sending(.delivering): "Sending"
    case .sending(.retrying): "Waiting to retry"
    case .sending(.blocked): "Send paused · Tap to retry"
    case .failed: "Failed to send"
    case .notDelivered: "Not delivered"
    case .needsUpdate: "Needs to update whisp"
    case .sent(_, _, _, true): "Replayed"
    case .sent(_, _, let opened, false): opened ? "They opened" : "Sent"
    case .received(_, _, false, true): "Replayed"
    case .received(_, _, false, false): "You opened"
    case .received(_, _, true, _): unreadCount > 1 ? "\(unreadCount) new \(mediaName)s" : "New \(mediaName)"
    case .idle: "Tap to send a whisp"
    }
  }

  func spokenText(unreadCount: UInt32) -> String {
    switch self {
    case .sent(_, _, _, true): "They replayed your \(mediaName)"
    case .sent(_, _, let opened, false): opened ? "They opened your \(mediaName)" : "You sent a \(mediaName)"
    case .received(_, _, false, true): "You replayed a \(mediaName)"
    case .received(_, _, false, false): "You opened a \(mediaName)"
    default: text(unreadCount: unreadCount)
    }
  }

  /// A paused send the friends list can retry in place.
  var isPaused: Bool { self == .sending(.blocked) }

  private var mediaName: String {
    switch mediaKind {
    case .photo: "photo"
    case .video: "video"
    case nil: "whisp"
    }
  }

  var mediaKind: MediaKind? {
    switch self {
    case .sent(let kind, _, _, _), .received(let kind, _, _, _): kind
    case .sending, .failed, .notDelivered, .needsUpdate, .idle: nil
    }
  }

  var date: Date? {
    switch self {
    case .sent(_, let at, _, _): at
    case .received(_, let at, _, _): at
    case .sending, .failed, .notDelivered, .needsUpdate, .idle: nil
    }
  }
}

extension Friend {
  /// This friend with their newest unread direct whisp as the latest
  /// activity, unless that already says so or a send of yours is in flight
  /// or stuck (`FriendStatus.init(_:)` decides which line wins).
  func showingUnread(_ newest: InboxItem?) -> Friend {
    guard unreadCount > 0, let newest, case .received(nil, nil, true, _) = FriendStatus(self) else { return self }
    var friend = self
    friend.activity = .received(mediaKind: newest.mediaKind, at: newest.receivedAt, unread: true, replayed: false)
    return friend
  }
}
