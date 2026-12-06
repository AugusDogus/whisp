import Foundation
import WhispCore

/// One person in the friends list, with any unread whisps from them.
struct FriendRow: Identifiable, Equatable, Sendable {
  let id: String
  let name: String
  let imageURL: URL?
  let streak: UInt32
  /// Oldest first.
  let unread: [InboxItem]
  /// False for a sender who is not (or no longer) in the friends list.
  let isFriend: Bool

  var latestUnread: Date? { unread.last?.receivedAt }
}

/// Joins friends with the inbox: people with unread whisps first (newest
/// activity on top), then everyone else alphabetically.
struct FriendRows: Equatable, Sendable {
  let unread: [FriendRow]
  let others: [FriendRow]

  init(friends: [Friend], inbox: [InboxItem], query: String = "") {
    let bySender = Dictionary(grouping: inbox, by: \.senderId)
      .mapValues { $0.sorted { $0.receivedAt < $1.receivedAt } }
    var rows = friends.map { friend in
      FriendRow(
        id: friend.id, name: friend.name, imageURL: friend.imageUrl.flatMap(URL.init(string:)),
        streak: friend.streak, unread: bySender[friend.id] ?? [], isFriend: true)
    }
    let known = Set(friends.map(\.id))
    for (senderId, items) in bySender where !known.contains(senderId) {
      let name = items.compactMap(\.senderName).first ?? "Someone"
      rows.append(FriendRow(id: senderId, name: name, imageURL: nil, streak: 0, unread: items, isFriend: false))
    }
    let trimmed = query.trimmingCharacters(in: .whitespaces)
    if !trimmed.isEmpty {
      rows = rows.filter { $0.name.localizedStandardContains(trimmed) }
    }
    unread = rows.filter { !$0.unread.isEmpty }
      .sorted { ($0.latestUnread ?? .distantPast) > ($1.latestUnread ?? .distantPast) }
    others = rows.filter { $0.unread.isEmpty && $0.isFriend }
      .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
  }

  var isEmpty: Bool { unread.isEmpty && others.isEmpty }
}
