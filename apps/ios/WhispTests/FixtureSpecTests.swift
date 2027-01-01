import Foundation
import Testing
import WhispCore

@testable import Whisp

/// `PreviewData` mirrors docs/native/fixtures.json, the snapshot fixture both
/// apps share, so iOS and Android renders of a screen show the same content.
@Suite @MainActor struct FixtureSpecTests {
  private struct Spec: Decodable {
    struct Account: Decodable { let id, name, username: String }
    struct Activity: Decodable {
      let kind: String
      let media: String?
      let at: Double?
      let unread: Bool?
      let opened: Bool?
      let state: String?
      let failure: String?
    }
    struct Friend: Decodable {
      let id, name: String
      let streak: UInt32
      let unread: UInt32?
      let streakEndsAt: Double?
      let encryptionReady: Bool?
      let activity: Activity?
    }
    struct Delivery: Decodable { let deliveryId, senderId, media: String; let at: Double; let groupId: String? }
    struct Send: Decodable {
      let jobId, media, status: String
      let to: [String]?
      let group: String?
      let at: Double
      let failure: String?
      let skipped: [String]?
    }
    struct Group: Decodable {
      let id, name, createdBy: String
      let members: [String]
      let lastMessageAt: Double?
      let lastSentByMe: Bool
      let unread: UInt32
    }
    struct Request: Decodable { let requestId, fromUserId, fromName: String }

    let clock: Date
    let account: Account
    let friends: [Friend]
    let inbox: [Delivery]
    let outbox: [Send]
    let requests: [Request]
    let groups: [Group]
    let groupInbox: [Delivery]
  }

  private func spec() throws -> Spec {
    let url = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
      .appending(path: "../../docs/native/fixtures.json")
    let decoder = JSONDecoder()
    decoder.dateDecodingStrategy = .iso8601
    return try decoder.decode(Spec.self, from: Data(contentsOf: url))
  }

  private func media(_ kind: MediaKind?) -> String? {
    kind.map { $0 == .video ? "video" : "photo" }
  }

  @Test func theClockAndAccountMatch() throws {
    let spec = try spec()
    #expect(PreviewData.clock == spec.clock)
    #expect(PreviewData.account.id == spec.account.id)
    #expect(PreviewData.account.name == spec.account.name)
    #expect(PreviewData.account.discordUsername == spec.account.username)
  }

  @Test func theRosterMatches() throws {
    let spec = try spec()
    let now = spec.clock
    let friends = PreviewData.friends(now: now)
    #expect(friends.map(\.id) == spec.friends.map(\.id))
    for (friend, expected) in zip(friends, spec.friends) {
      #expect(friend.name == expected.name)
      #expect(friend.streak == expected.streak, "\(friend.id) streak")
      #expect(friend.unreadCount == (expected.unread ?? 0), "\(friend.id) unread")
      #expect(friend.encryptionReady == (expected.encryptionReady ?? true), "\(friend.id) encryption")
      #expect(friend.streakExpiresAt == expected.streakEndsAt.map { now.addingTimeInterval($0) }, "\(friend.id) streak clock")
      #expect(describe(friend.activity, now: now) == describe(expected.activity), "\(friend.id) activity")
    }
  }

  @Test func inboxOutboxAndRequestsMatch() throws {
    let spec = try spec()
    let now = spec.clock
    #expect(
      PreviewData.inbox(now: now).map { "\($0.deliveryId) \($0.senderId) \(media($0.mediaKind) ?? "") \($0.receivedAt)" }
        == spec.inbox.map { "\($0.deliveryId) \($0.senderId) \($0.media) \(now.addingTimeInterval($0.at))" })
    #expect(
      PreviewData.outbox(now: now).map { describe($0, now: now) }
        == spec.outbox.map {
          "\($0.jobId) \($0.media) \($0.to ?? []) \($0.group ?? "-") \(now.addingTimeInterval($0.at)) \($0.status) \($0.failure ?? "-") \($0.skipped ?? [])"
        })
    #expect(PreviewData.requests.map(\.requestId) == spec.requests.map(\.requestId))
    #expect(PreviewData.requests.map(\.fromName) == spec.requests.map(\.fromName))
  }

  @Test func groupsMatch() throws {
    let spec = try spec()
    let now = spec.clock
    let groups = PreviewData.groups(now: now)
    #expect(groups.map(\.id) == spec.groups.map(\.id))
    for (group, expected) in zip(groups, spec.groups) {
      #expect(group.name == expected.name)
      #expect(Int(group.memberCount) == expected.members.count)
      #expect(group.memberAvatars.map(\.userId) == expected.members)
      #expect(group.lastMessageAt == expected.lastMessageAt.map { now.addingTimeInterval($0) })
      #expect(group.lastSentByMe == expected.lastSentByMe)
      #expect(group.unreadCount == expected.unread)
      let details = try #require(PreviewData.groupDetails[group.id])
      #expect(details.createdById == expected.createdBy)
      #expect(details.members.map(\.id) == expected.members)
    }
    let groupInbox = PreviewData.groupInbox(now: now).values.flatMap { $0 }.sorted { $0.deliveryId < $1.deliveryId }
    #expect(
      groupInbox.map { "\($0.deliveryId) \($0.groupId ?? "") \($0.senderId) \(media($0.mediaKind) ?? "") \($0.receivedAt)" }
        == spec.groupInbox.map {
          "\($0.deliveryId) \($0.groupId ?? "") \($0.senderId) \($0.media) \(now.addingTimeInterval($0.at))"
        })
  }

  private func describe(_ activity: FriendActivity?, now: Date) -> String {
    switch activity {
    case nil: "none"
    case .received(let kind, let at, let unread, _)?: "received \(media(kind) ?? "") \(at.timeIntervalSince(now)) \(unread)"
    case .sent(let kind, let at, let opened, _)?: "sent \(media(kind) ?? "") \(at.timeIntervalSince(now)) \(opened)"
    case .sending(_, let state)?: "sending \(state)"
    case .sendFailed(let kind, let failure)?: "failed \(media(kind) ?? "") \(failure)"
    }
  }

  private func describe(_ activity: Spec.Activity?) -> String {
    guard let activity else { return "none" }
    switch activity.kind {
    case "received": return "received \(activity.media ?? "") \(activity.at ?? 0) \(activity.unread ?? false)"
    case "sent": return "sent \(activity.media ?? "") \(activity.at ?? 0) \(activity.opened ?? false)"
    case "sending": return "sending \(activity.state ?? "")"
    case "failed": return "failed \(activity.media ?? "") \(activity.failure ?? "")"
    default: return "unknown \(activity.kind)"
    }
  }

  private func describe(_ item: OutboxItem, now: Date) -> String {
    let (status, failure): (String, String) =
      switch item.status {
      case .sending: ("sending", "-")
      case .blocked(_, let failure): ("paused", "\(failure)")
      case .failed(_, let failure): ("failed", "\(failure)")
      case .sent: ("sent", "-")
      }
    return
      "\(item.jobId) \(media(item.mediaKind) ?? "") \(item.recipientIds) \(item.groupId ?? "-") \(item.createdAt) \(status) \(failure) \(item.skippedRecipientIds)"
  }
}
