#if DEBUG
  import SwiftUI
  import UIKit
  import WhispCore

  /// The shared snapshot fixture, docs/native/fixtures.json (content contract
  /// section 14): Android renders the same people, groups and states.
  /// `FixtureSpecTests` checks this mirrors that file.
  enum PreviewData {
    /// The fixture's fixed instant, 2026-12-05T12:00Z.
    static let clock = Date(timeIntervalSince1970: 1_796_472_000)

    static let account = Account(id: "u-me", name: "Alex Rivera", imageUrl: nil, discordUsername: "alexr")

    static func history() -> FriendHistoryPage {
      let today = Calendar.current.startOfDay(for: clock)
      func entry(_ minute: Int, sent: Bool, opened: Int?, kind: MediaKind = .photo) -> FriendHistoryEntry {
        FriendHistoryEntry(
          id: String(minute), sentByMe: sent, sentAt: today.addingTimeInterval(Double(minute * 60)),
          openedAt: opened.map { today.addingTimeInterval(Double($0 * 60)) }, mediaKind: kind)
      }
      return FriendHistoryPage(
        sent: 142, received: 128,
        entries: [
          entry(702, sent: false, opened: nil, kind: .video), entry(694, sent: true, opened: 697, kind: .video),
          entry(693, sent: true, opened: 693), entry(609, sent: false, opened: 609, kind: .video),
          entry(544, sent: true, opened: nil, kind: .video),
          entry(-115, sent: true, opened: 487), entry(-134, sent: false, opened: -118),
          entry(-327, sent: true, opened: -321), entry(-339, sent: false, opened: -331),
        ], nextCursor: nil)
    }

    static func friends(now: Date = AppClock.now) -> [Friend] {
      [
        Friend(
          id: "u-maya", name: "Maya Chen", imageUrl: nil, streak: 12, discordId: "100000000000000001",
          streakExpiresAt: nil, bothSentToday: true, unreadCount: 2,
          activity: .received(mediaKind: .photo, at: now.addingTimeInterval(-2 * 60), unread: true),
          stats: FriendshipStats(since: Date(timeIntervalSince1970: 1_734_264_000), sent: 142, received: 128, bestStreak: 21)),
        Friend(
          id: "u-theo", name: "Theo Park", imageUrl: nil, streak: 4, discordId: "100000000000000002",
          streakExpiresAt: now.addingTimeInterval(2.5 * 3600), unreadCount: 0,
          activity: .sending(mediaKind: .photo, state: .uploading)),
        Friend(
          id: "u-jordan", name: "Jordan Lee", imageUrl: nil, streak: 0,
          activity: .sent(mediaKind: .video, at: now.addingTimeInterval(-40 * 60), opened: true)),
        Friend(
          id: "u-priya", name: "Priya Natarajan", imageUrl: nil, streak: 27, discordId: "100000000000000004",
          unreadCount: 1, activity: .received(mediaKind: .video, at: now.addingTimeInterval(-3 * 3600), unread: true)),
        Friend(
          id: "u-sam", name: "Sam Okafor", imageUrl: nil, streak: 0,
          activity: .sent(mediaKind: .photo, at: now.addingTimeInterval(-5 * 3600), opened: false)),
        Friend(
          id: "u-ava", name: "Ava Thompson", imageUrl: nil, streak: 3, activity: .sendFailed(mediaKind: .photo, failure: .expired)),
        Friend(
          id: "u-noah", name: "Noah Kim", imageUrl: nil, streak: 0,
          activity: .received(mediaKind: .photo, at: now.addingTimeInterval(-26 * 3600), unread: false)),
        Friend(id: "u-lena", name: "Lena Fischer", imageUrl: nil, streak: 0, encryptionReady: false),
        Friend(
          id: "u-omar", name: "Omar Haddad", imageUrl: nil, streak: 9,
          activity: .sending(mediaKind: .photo, state: .blocked)),
        Friend(
          id: "u-eli", name: "Eli Novak", imageUrl: nil, streak: 0, activity: .sending(mediaKind: .photo, state: .retrying)),
        Friend(id: "u-iris", name: "Iris Moreau", imageUrl: nil, streak: 0),
      ]
    }

    static func inbox(now: Date = AppClock.now) -> [InboxItem] {
      [
        InboxItem(
          deliveryId: "d-1", messageId: "m-1", senderId: "u-maya", senderName: "Maya Chen",
          receivedAt: now.addingTimeInterval(-30 * 60), mediaKind: .photo),
        InboxItem(
          deliveryId: "d-2", messageId: "m-2", senderId: "u-maya", senderName: "Maya Chen",
          receivedAt: now.addingTimeInterval(-2 * 60), mediaKind: .photo),
        InboxItem(
          deliveryId: "d-3", messageId: "m-3", senderId: "u-priya", senderName: "Priya Natarajan",
          receivedAt: now.addingTimeInterval(-3 * 3600), mediaKind: .video),
      ]
    }

    static func outbox(now: Date = AppClock.now) -> [OutboxItem] {
      [
        OutboxItem(
          jobId: "j-1", mediaKind: .photo, recipientIds: ["u-theo", "u-ava"], createdAt: now.addingTimeInterval(-20),
          status: .sending(lastError: nil)),
        OutboxItem(
          jobId: "j-2", mediaKind: .photo, recipientIds: ["u-omar"], createdAt: now.addingTimeInterval(-3600),
          status: .blocked(reason: "Device key is not registered.", failure: .deviceUnavailable)),
        OutboxItem(
          jobId: "j-5", mediaKind: .photo, recipientIds: ["u-lena"], createdAt: now.addingTimeInterval(-4000),
          status: .failed(reason: "Recipient keys missing.", failure: .recipientUpdateRequired)),
        OutboxItem(
          jobId: "j-4", mediaKind: .photo, recipientIds: ["u-sam", "u-noah"], createdAt: now.addingTimeInterval(-5400),
          status: .sent,
          recipients: [
            RecipientDelivery(userId: "u-sam", status: .delivered),
            RecipientDelivery(userId: "u-noah", status: .skipped),
          ]),
        OutboxItem(
          jobId: "j-3", mediaKind: .video, recipientIds: [], createdAt: now.addingTimeInterval(-7200), status: .sent,
          groupId: "g-climb"),
      ]
    }

    static let requests: [FriendRequest] = [
      FriendRequest(requestId: "r-1", fromUserId: "u-riley", fromName: "Riley Brooks"),
      FriendRequest(requestId: "r-2", fromUserId: "u-kai", fromName: "Kai Nakamura"),
    ]

    static let directory: [UserSearchResult] = [
      UserSearchResult(id: "u-bea", name: "Bea Alvarez", imageUrl: nil, relationship: .none),
      UserSearchResult(id: "u-maya", name: "Maya Chen", imageUrl: nil, relationship: .friend),
      UserSearchResult(id: "u-quinn", name: "Quinn Ellis", imageUrl: nil, relationship: .requestPending),
    ]

    static func groups(now: Date = AppClock.now) -> [GroupSummary] {
      [
        GroupSummary(
          id: "g-climb", name: "Climbing crew", memberCount: 5,
          memberAvatars: ["u-me", "u-maya", "u-theo", "u-priya", "u-jordan"].map { GroupMemberAvatar(userId: $0, imageUrl: nil) },
          lastMessageAt: now.addingTimeInterval(-15 * 60), lastSentByMe: false, unreadCount: 2),
        GroupSummary(
          id: "g-fam", name: "Family", memberCount: 3,
          memberAvatars: ["u-me", "u-noah", "u-lena"].map { GroupMemberAvatar(userId: $0, imageUrl: nil) },
          lastMessageAt: now.addingTimeInterval(-6 * 3600), lastSentByMe: true, unreadCount: 0),
      ]
    }

    static let groupDetails: [String: GroupDetails] = [
      "g-climb": GroupDetails(
        id: "g-climb", name: "Climbing crew", createdById: "u-me",
        members: [
          GroupMember(id: "u-me", name: "Alex Rivera", imageUrl: nil, discordId: nil),
          GroupMember(id: "u-maya", name: "Maya Chen", imageUrl: nil, discordId: nil),
          GroupMember(id: "u-theo", name: "Theo Park", imageUrl: nil, discordId: nil),
          GroupMember(id: "u-priya", name: "Priya Natarajan", imageUrl: nil, discordId: nil),
          GroupMember(id: "u-jordan", name: "Jordan Lee", imageUrl: nil, discordId: nil),
        ]),
      "g-fam": GroupDetails(
        id: "g-fam", name: "Family", createdById: "u-noah",
        members: [
          GroupMember(id: "u-me", name: "Alex Rivera", imageUrl: nil, discordId: nil),
          GroupMember(id: "u-noah", name: "Noah Kim", imageUrl: nil, discordId: nil),
          GroupMember(id: "u-lena", name: "Lena Fischer", imageUrl: nil, discordId: nil),
        ]),
    ]

    /// Conversations not listed here are post-quantum.
    static let encryption: [ConversationTarget: ConversationEncryption] = [
      .direct(userId: "u-noah"): .downgraded(classicalUserIds: ["u-noah"]),
      .direct(userId: "u-lena"): .notEstablished,
      .direct(userId: "u-sam"): .classical,
      .group(groupId: "g-climb"): .downgraded(classicalUserIds: ["u-priya", "u-me"]),
    ]

    static func groupInbox(now: Date = AppClock.now) -> [String: [InboxItem]] {
      [
        "g-climb": [
          InboxItem(
            deliveryId: "gd-1", messageId: "gm-1", senderId: "u-theo", senderName: "Theo Park",
            receivedAt: now.addingTimeInterval(-15 * 60), mediaKind: .photo, groupId: "g-climb"),
          InboxItem(
            deliveryId: "gd-2", messageId: "gm-2", senderId: "u-maya", senderName: "Maya Chen",
            receivedAt: now.addingTimeInterval(-50 * 60), mediaKind: .video, groupId: "g-climb"),
        ]
      ]
    }

    static let blocked: [BlockedUser] = [BlockedUser(id: "u-spam", name: "Definitely Not Spam", imageUrl: nil)]

    static func devices(now: Date = AppClock.now) -> [RegisteredDevice] {
      [
        RegisteredDevice(id: "dev-1", name: "Alex's iPhone", createdAt: now.addingTimeInterval(-40 * 86400), isCurrent: true),
        RegisteredDevice(id: "dev-2", name: "Pixel 9", createdAt: now.addingTimeInterval(-12 * 86400), isCurrent: false),
        RegisteredDevice(id: "dev-3", name: nil, createdAt: now.addingTimeInterval(-90 * 86400), isCurrent: false),
      ]
    }

    static func profile(for userId: String, name: String, now: Date = AppClock.now) -> DiscordProfile {
      DiscordProfile(
        name: name,
        username: userId == account.id ? account.discordUsername : name.split(separator: " ").first.map { $0.lowercased() },
        avatarUrl: nil,
        cosmetics: DiscordCosmetics(
          bannerUrl: nil, accentColor: userId == "u-me" ? 0x5B3FD0 : 0xC2410C, avatarDecorationUrl: nil,
          guildTag: GuildTag(tag: "WHSP", badgeUrl: nil), nameplateUrl: nil,
          badges: ["HypeSquad Balance", "Active Developer", "Early Supporter"], lastSyncedAt: now),
        needsRefresh: false)
    }

    @MainActor
    static var capture: Capture {
      let url = URL.temporaryDirectory.appending(path: "preview-capture.jpg")
      let data = SampleArtwork.photo(seed: 0) ?? Data()
      do { try data.write(to: url, options: .atomic) } catch {
        assertionFailure("Writing the preview capture failed: \(error)")
      }
      return Capture(fileURL: url, media: .photo(UIImage(data: data) ?? UIImage()))
    }
  }

  /// Ready-made app states for previews and snapshot tests.
  enum PreviewEnvironment {
    case signedOut
    case restoring
    case locked
    case signedIn
    case reviewing
    case loadingFriends
    case notImplemented
    case empty
    /// Signed in, but the content policy must be accepted before sending.
    case termsRequired

    @MainActor
    func makeModel(latency: Duration = .milliseconds(450)) -> AppModel {
      let core = PreviewCore(
        behavior: self == .notImplemented ? .notImplemented : .working,
        friends: self == .empty ? [] : PreviewData.friends(),
        inbox: self == .empty ? [] : PreviewData.inbox(),
        requests: self == .empty ? [] : PreviewData.requests,
        groups: self == .empty ? [] : PreviewData.groups(),
        safety: self == .termsRequired ? .acceptanceRequired(policyVersion: contentPolicyVersion()) : .allowed,
        latency: latency)
      let model = AppModel(
        core: core, sends: InProcessSends(core: core), camera: CameraModel(source: .sample), directories: nil,
        preferences: .ephemeral(onboarded: true),
        settings: BuildSettings(apiBaseURL: "http://localhost:3000", transportSecurity: .allowCleartextForDevelopment))
      let signedIn = SessionState.signedIn(account: PreviewData.account)
      switch self {
      case .signedOut:
        model.seedForPreview(session: .signedOut)
      case .restoring:
        model.seedForPreview(session: .unknown)
      case .locked:
        model.seedForPreview(session: .unknown, startupProblem: Problem(CoreError.ProtectedDataUnavailable))
      case .signedIn:
        model.seedForPreview(
          session: signedIn, friends: .loaded(PreviewData.friends()), inbox: PreviewData.inbox(),
          outbox: PreviewData.outbox(), requests: PreviewData.requests, groups: PreviewData.groups())
      case .reviewing:
        model.seedForPreview(
          session: signedIn, friends: .loaded(PreviewData.friends()), inbox: PreviewData.inbox(),
          groups: PreviewData.groups())
        model.camera.present(PreviewData.capture)
      case .loadingFriends:
        model.seedForPreview(session: signedIn)
      case .notImplemented:
        model.seedForPreview(
          session: signedIn, friends: .failed(Problem(CoreError.NotImplemented(operation: "friends"))))
      case .empty:
        model.seedForPreview(session: signedIn, friends: .loaded([]))
      case .termsRequired:
        model.seedForPreview(session: signedIn, friends: .loaded(PreviewData.friends()), groups: PreviewData.groups())
      }
      return model
    }

    @MainActor
    func viewerModel() -> ViewerModel {
      let core = PreviewCore(behavior: self == .notImplemented ? .notImplemented : .working, latency: .zero)
      let maya = Person(id: "u-maya", name: "Maya Chen", imageURL: nil)
      let inbox = PreviewData.inbox()
      let request = ViewerRequest(ViewerEntry(item: inbox[0], sender: maya), [ViewerEntry(item: inbox[1], sender: maya)])
      return ViewerModel(request: request, core: core)
    }

    /// Priya's video whisp.
    @MainActor
    func videoViewerModel() -> ViewerModel {
      let core = PreviewCore(latency: .zero)
      let item = PreviewData.inbox()[2]
      return ViewerModel(
        request: ViewerRequest(ViewerEntry(item: item, sender: Person(id: "u-priya", name: "Priya Natarajan", imageURL: nil))),
        core: core)
    }
  }

  extension Capture {
    /// The photo, or an empty image for videos (previews only).
    var displayImage: UIImage {
      if case .photo(let image) = media { image } else { UIImage() }
    }
  }

  extension View {
    @MainActor
    func previewEnvironment(_ environment: PreviewEnvironment, latency: Duration = .milliseconds(450)) -> some View {
      let model = environment.makeModel(latency: latency)
      return self.environment(model).environment(model.router)
    }
  }

  /// A local inbox for the normal app, including the viewer and History.
  extension DemoRuntime {
    @MainActor static func receipts() -> AppRuntime {
      let now = AppClock.now
      var histories: [String: FriendHistoryPage] = [:]
      func row(
        _ name: String, _ id: String, _ streak: UInt32, _ minutes: Int, _ kind: MediaKind,
        sent: Bool, opened: Bool, earlierPhoto: Bool = false
      ) -> Friend {
        let at = now.addingTimeInterval(Double(-minutes * 60))
        let activity: FriendActivity = sent
          ? .sent(mediaKind: kind, at: at, opened: opened)
          : .received(mediaKind: kind, at: at, unread: !opened)
        func entry(_ offset: TimeInterval, _ outgoing: Bool, _ media: MediaKind, _ seen: Bool) -> FriendHistoryEntry {
          let date = at.addingTimeInterval(-offset)
          return FriendHistoryEntry(
            id: "\(id)-\(offset)", sentByMe: outgoing, sentAt: date,
            openedAt: seen ? date.addingTimeInterval(20) : nil, mediaKind: media)
        }
        let entries = [
          entry(0, sent, kind, opened), entry(600, false, .photo, !earlierPhoto),
          entry(900, true, .video, false), entry(1200, true, .photo, true), entry(3600, false, .video, true),
        ]
        let outgoing = entries.count { $0.sentByMe }
        histories[id] = FriendHistoryPage(
          sent: UInt32(outgoing), received: UInt32(entries.count - outgoing), entries: entries, nextCursor: nil)
        return Friend(
          id: id, name: name, imageUrl: nil, streak: streak,
          unreadCount: UInt32(entries.count { !$0.sentByMe && $0.openedAt == nil }), activity: activity)
      }
      let friends = [
        row("Maya Chen", "lotus", 12, 2, .photo, sent: false, opened: false, earlierPhoto: true),
        row("Priya Natarajan", "sunflower", 0, 9, .video, sent: false, opened: false),
        row("Eli Novak", "zebra", 0, 14, .video, sent: false, opened: false, earlierPhoto: true),
        row("Sam Okafor", "snowflake", 0, 18, .photo, sent: true, opened: false),
        row("Theo Park", "owl", 4, 27, .video, sent: true, opened: false),
        row("Ava Thompson", "earth", 3, 40, .photo, sent: true, opened: true),
        row("Jordan Lee", "guitar", 0, 60, .video, sent: true, opened: true),
        row("Noah Kim", "leaf", 0, 120, .photo, sent: false, opened: true),
        row("Omar Haddad", "penguin", 9, 180, .video, sent: false, opened: true),
      ]
      var inbox: [InboxItem] = []
      for friend in friends {
        for entry in histories[friend.id]?.entries ?? [] where !entry.sentByMe && entry.openedAt == nil {
          inbox.append(InboxItem(
            deliveryId: entry.id, messageId: entry.id, senderId: friend.id, senderName: friend.name,
            receivedAt: entry.sentAt, mediaKind: entry.mediaKind))
        }
      }
      inbox.sort { $0.receivedAt < $1.receivedAt }
      let core = PreviewCore(friends: friends, inbox: inbox, requests: [], groups: [], latency: .zero, histories: histories)
      let model = AppModel(
        core: core, sends: InProcessSends(core: core), camera: CameraModel(source: .sample),
        directories: nil, preferences: .ephemeral(onboarded: true))
      model.router.tab = .friends
      return AppRuntime(model: model, scheduler: nil, push: nil)
    }
  }

  /// `-WhispDemo`: the full app on the in-memory core, for the Simulator.
  enum DemoRuntime {
    @MainActor
    static func make(preferences: AppPreferences = .standard) -> AppRuntime {
      let core = PreviewCore()
      let camera = CaptureEngine.hasCamera ? CameraModel.live() : CameraModel(source: .sample)
      let model = AppModel(
        core: core, sends: InProcessSends(core: core), camera: camera, directories: nil, preferences: preferences)
      return AppRuntime(model: model, scheduler: nil, push: nil)
    }
  }
#endif
