import Foundation
import Security
import Testing
import UserNotifications
import WhispCore

@testable import Whisp

@Suite struct BuildSettingsTests {
  @Test func readsDebugSettings() throws {
    let settings = try BuildSettings.parse(infoDictionary: [
      "WhispAPIBaseURL": "http://localhost:3000", "WhispAllowsCleartextHTTP": "YES",
    ]).get()
    #expect(settings == BuildSettings(apiBaseURL: "http://localhost:3000", transportSecurity: .allowCleartextForDevelopment))
  }

  @Test func defaultsToRequiringHttps() throws {
    let settings = try BuildSettings.parse(infoDictionary: ["WhispAPIBaseURL": "https://preview.example"]).get()
    #expect(settings.transportSecurity == .requireHttps)
  }

  @Test func rejectsMissingOrUnexpandedURL() {
    #expect(BuildSettings.parse(infoDictionary: [:]) == .failure(.missingSetting(key: "WhispAPIBaseURL")))
    #expect(
      BuildSettings.parse(infoDictionary: ["WhispAPIBaseURL": "$(WHISP_API_BASE_URL)"])
        == .failure(.missingSetting(key: "WhispAPIBaseURL")))
  }

  @Test func rejectsUnknownCleartextValue() {
    #expect(
      BuildSettings.parse(infoDictionary: ["WhispAPIBaseURL": "https://a.example", "WhispAllowsCleartextHTTP": "maybe"])
        == .failure(.invalidSetting(key: "WhispAllowsCleartextHTTP", value: "maybe")))
  }

  /// The Simulator doesn't report protection classes, so this checks the plan `prepare()` applies.
  @Test func cacheIsLockedWithTheDeviceAndAppDataAfterFirstUnlock() {
    let directories = AppDirectories(appData: URL(filePath: "/data"), cache: URL(filePath: "/cache"))
    let protections = Dictionary(uniqueKeysWithValues: directories.protections.map { ($0.directory, $0.protection) })
    #expect(protections == [directories.appData: .completeUntilFirstUserAuthentication, directories.cache: .complete])
  }

  @Test @MainActor func bundledSettingsBuildAValidCore() throws {
    let settings = try BuildSettings.parse(infoDictionary: Bundle.main.infoDictionary ?? [:]).get()
    let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
    let directories = AppDirectories(appData: root.appending(path: "data"), cache: root.appending(path: "cache"))
    _ = try WhispCore(config: .live(settings: settings, directories: directories), secureStore: KeychainStore(service: "whisp.tests"))
  }
}

@Suite struct ProblemTests {
  @Test func mapsRecoverableCases() {
    #expect(Problem(CoreError.Network(reason: "timeout")).kind == .offline)
    #expect(Problem(CoreError.Unauthorized).kind == .signedOut)
    #expect(Problem(CoreError.NotSignedIn).kind == .signedOut)
    #expect(Problem(CoreError.ProtectedDataUnavailable).kind == .locked)
  }

  @Test func keepsTheCoreMessageForFailures() {
    let error = CoreError.Storage(operation: "job write", reason: "disk full")
    let problem = Problem(error)
    #expect(problem.kind == .failure)
    #expect(problem.message.contains(error.localizedDescription))
  }

  @Test func passesProblemsThrough() {
    let original = Problem(kind: .offline, title: "t", message: "m")
    #expect(Problem(original) == original)
  }
}

@Suite struct KeychainStoreTests {
  @Test func roundTripsAndDeletes() throws {
    let store = KeychainStore(service: "whisp.tests.\(UUID().uuidString)")
    #expect(try store.get(key: "k") == nil)
    try store.set(key: "k", value: Data("one".utf8))
    try store.set(key: "k", value: Data("two".utf8))
    #expect(try store.get(key: "k") == Data("two".utf8))
    try store.delete(key: "k")
    try store.delete(key: "k")
    #expect(try store.get(key: "k") == nil)
  }

  /// Background sends read the session while the phone is locked.
  @Test func itemsStayReadableAfterFirstUnlock() throws {
    let service = "whisp.tests.\(UUID().uuidString)"
    let store = KeychainStore(service: service)
    try store.set(key: "k", value: Data("one".utf8))
    defer { try? store.delete(key: "k") }
    let query: [String: Any] = [
      kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
      kSecAttrAccount as String: "k", kSecReturnAttributes as String: true,
    ]
    var item: CFTypeRef?
    #expect(SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess)
    let attributes = try #require(item as? [String: Any])
    #expect(attributes[kSecAttrAccessible as String] as? String == kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly as String)
  }
}

@Suite struct FriendRowsTests {
  let now = Date(timeIntervalSince1970: 1_000_000)

  @Test func putsUnreadFirstWithUnknownSendersAhead() {
    let friends = [
      Friend(id: "b", name: "Bea", imageUrl: nil, streak: 0, unreadCount: 1),
      Friend(id: "a", name: "Abe", imageUrl: nil, streak: 3),
    ]
    let inbox = [
      InboxItem(
        deliveryId: "1", messageId: "m1", senderId: "z", senderName: "Zoe", receivedAt: now, mediaKind: .video),
      InboxItem(deliveryId: "2", messageId: "m2", senderId: "b", senderName: "Bea", receivedAt: now, mediaKind: .photo),
    ]
    let rows = FriendRows(friends: friends, inbox: inbox)
    #expect(rows.rows.map(\.id) == ["z", "b", "a"])
    #expect(rows.rows[0].isFriend == false)
    #expect(rows.rows[0].friend.unreadCount == 1)
    #expect(rows.rows[0].friend.activity == .received(mediaKind: .video, at: now, unread: true, replayed: false))
  }

  /// Waiting whisps win over the latest outgoing activity (design.md 3.1).
  @Test func unreadFriendReadsNewWhispOverTheirLatestActivity() {
    let sent = Friend(
      id: "m", name: "Maya", imageUrl: nil, streak: 0, unreadCount: 3,
      activity: .sent(mediaKind: .photo, at: now, opened: false))
    #expect(FriendStatus(sent).text == "New whisp")
    let opened = Friend(
      id: "s", name: "Sam", imageUrl: nil, streak: 0, unreadCount: 1,
      activity: .sent(mediaKind: nil, at: now, opened: true))
    let older = now.addingTimeInterval(-600)
    let inbox = [
      InboxItem(deliveryId: "1", messageId: "m1", senderId: "s", senderName: "Sam", receivedAt: older, mediaKind: .video)
    ]
    let row = FriendRows(friends: [opened], inbox: inbox).rows[0]
    #expect(FriendStatus(row.friend) == .received(.video, at: older, unread: true, replayed: false))
    #expect(FriendStatus(row.friend).text == "New video")
    // A send in flight keeps its line.
    let sending = Friend(
      id: "t", name: "Theo", imageUrl: nil, streak: 0, unreadCount: 2,
      activity: .sending(mediaKind: .photo, state: .uploading))
    #expect(FriendStatus(sending).text == "Sending")
  }

  @Test func inlineCountsOnlyNameCompleteMatchingDirectQueues() {
    let maya = Friend(id: "m", name: "Maya", imageUrl: nil, streak: 0, unreadCount: 2,
      activity: .sending(mediaKind: .photo, state: .blocked))
    func item(_ id: String, _ kind: MediaKind?, group: String? = nil) -> InboxItem {
      InboxItem(deliveryId: id, messageId: id, senderId: "m", senderName: "Maya", receivedAt: now, mediaKind: kind, groupId: group)
    }
    func line(_ inbox: [InboxItem]) -> String {
      let row = FriendRows(friends: [maya], inbox: inbox).rows[0]
      return row.status.text(unreadCount: row.friend.unreadCount)
    }
    let photo = item("1", .photo)
    let video = item("2", .video)
    #expect(line([photo, item("3", .photo), item("4", .video, group: "g")]) == "2 new photos")
    #expect(line([video, item("3", .video)]) == "2 new videos")
    #expect(line([photo, video]) == "2 new whisps")
    #expect(line([photo]) == "2 new whisps")
    #expect(line([photo, item("3", nil)]) == "2 new whisps")
    #expect(line([]) == "2 new whisps")
    #expect(FriendRows(friends: [], inbox: [item("4", .video, group: "g")]).isEmpty)
  }

  @Test func ordersSendingThenChronologicalRegardlessOfUnreadThenIdleByName() {
    let friends = [
      Friend(id: "idle-z", name: "Zed", imageUrl: nil, streak: 0),
      Friend(
        id: "old", name: "Old", imageUrl: nil, streak: 0,
        activity: .received(mediaKind: .photo, at: now.addingTimeInterval(-7200), unread: false, replayed: false)),
      Friend(id: "idle-a", name: "Abe", imageUrl: nil, streak: 0),
      Friend(
        id: "recent", name: "Recent", imageUrl: nil, streak: 0,
        activity: .sent(mediaKind: .photo, at: now.addingTimeInterval(-60), opened: true, replayed: false)),
      Friend(
        id: "paused", name: "Paused", imageUrl: nil, streak: 0, activity: .sending(mediaKind: .photo, state: .blocked)),
      Friend(
        id: "unread-old", name: "Unread Old", imageUrl: nil, streak: 0, unreadCount: 1,
        activity: .received(mediaKind: .photo, at: now.addingTimeInterval(-3600), unread: true, replayed: false)),
      Friend(
        id: "unread-new", name: "Unread New", imageUrl: nil, streak: 0, unreadCount: 2,
        activity: .sent(mediaKind: .photo, at: now, opened: false, replayed: false)),
    ]
    let inbox = [
      InboxItem(
        deliveryId: "1", messageId: "m1", senderId: "unread-new", senderName: nil, receivedAt: now.addingTimeInterval(-5),
        mediaKind: .photo)
    ]
    let expected = ["paused", "unread-new", "recent", "unread-old", "old", "idle-a", "idle-z"]
    #expect(FriendRows(friends: friends, inbox: inbox).rows.map(\.id) == expected)

    // Opening unread-old must keep it in the exact same chronological spot.
    let openedFriends = friends.map { friend -> Friend in
      guard friend.id == "unread-old" else { return friend }
      var copy = friend
      copy.unreadCount = 0
      copy.activity = .received(mediaKind: .photo, at: now.addingTimeInterval(-3600), unread: false, replayed: false)
      return copy
    }
    #expect(FriendRows(friends: openedFriends, inbox: inbox).rows.map(\.id) == expected)
  }

  /// In-flight and stuck sends tie on rank, so they sort by name, as on Android.
  @Test func ordersSendsInFlightByName() {
    let friends = [
      Friend(id: "theo", name: "Theo", imageUrl: nil, streak: 0, activity: .sending(mediaKind: .photo, state: .uploading)),
      Friend(id: "ava", name: "Ava", imageUrl: nil, streak: 0, activity: .sendFailed(mediaKind: .photo, failure: .expired)),
      Friend(id: "omar", name: "Omar", imageUrl: nil, streak: 0, activity: .sending(mediaKind: .photo, state: .blocked)),
      Friend(id: "eli", name: "Eli", imageUrl: nil, streak: 0, activity: .sending(mediaKind: .video, state: .retrying)),
    ]
    #expect(FriendRows(friends: friends, inbox: []).rows.map(\.id) == ["ava", "eli", "omar", "theo"])
  }

  @Test func filtersByQuery() {
    let friends = [
      Friend(id: "a", name: "Maya Chen", imageUrl: nil, streak: 0),
      Friend(id: "b", name: "Theo", imageUrl: nil, streak: 0),
    ]
    let rows = FriendRows(friends: friends, inbox: [])
    #expect(rows.matching("chen").map(\.id) == ["a"])
    #expect(rows.matching("unknown").isEmpty)
    #expect(rows.matching("") == rows.rows)
  }

  @Test func statusTextNamesDirectionAndUnreadMedia() {
    #expect(FriendStatus(.sending(mediaKind: .photo, state: .uploading)).text == "Sending")
    #expect(FriendStatus(.sending(mediaKind: .photo, state: .retrying)).text == "Waiting to retry")
    #expect(FriendStatus(.sending(mediaKind: .photo, state: .blocked)).text == "Send paused · Tap to retry")
    #expect(FriendStatus(.sendFailed(mediaKind: .video, failure: .unknown)).text == "Failed to send")
    for (kind, noun) in [(MediaKind.photo, "photo"), (.video, "video"), (nil, "whisp")] as [(MediaKind?, String)] {
      #expect(FriendStatus(.sent(mediaKind: kind, at: now, opened: false, replayed: false)).text == "Sent")
      #expect(FriendStatus(.sent(mediaKind: kind, at: now, opened: true, replayed: false)).text == "They opened")
      #expect(FriendStatus(.sent(mediaKind: kind, at: now, opened: true, replayed: true)).text == "Replayed")
      #expect(FriendStatus(.received(mediaKind: kind, at: now, unread: true, replayed: false)).text == "New \(noun)")
      #expect(FriendStatus(.received(mediaKind: kind, at: now, unread: false, replayed: false)).text == "You opened")
      #expect(FriendStatus(.received(mediaKind: kind, at: now, unread: false, replayed: true)).text == "Replayed")
    }
    #expect(FriendStatus(nil).text == "Tap to send a whisp")
  }

  @Test func relativeTimeMatchesExpo() {
    #expect(RelativeTime.short(now.addingTimeInterval(30), now: now) == "Just now")
    #expect(RelativeTime.short(now.addingTimeInterval(-59), now: now) == "Just now")
    #expect(RelativeTime.short(now.addingTimeInterval(-3 * 60), now: now) == "3m ago")
    #expect(RelativeTime.short(now.addingTimeInterval(-2 * 3600), now: now) == "2h ago")
    #expect(RelativeTime.short(now.addingTimeInterval(-86400), now: now) == "1d ago")
    #expect(RelativeTime.short(now.addingTimeInterval(-15 * 86400), now: now) == "2w ago")
    #expect(!RelativeTime.short(now.addingTimeInterval(-60 * 86400), now: now).hasSuffix("ago"))
  }
}

@Suite struct PushSettingsTests {
  @Test func onlyAlertsForTheClaimedDeliveryAreRemoved() {
    func alert(_ id: String, _ data: [AnyHashable: Any]) -> UNNotificationRequest {
      let content = UNMutableNotificationContent()
      content.userInfo = data
      return UNNotificationRequest(identifier: id, content: content, trigger: nil)
    }
    let message = ["type": "message", "senderId": "u1", "deliveryId": "d1"]
    let requests = [
      alert("direct", ["body": message]),
      alert("duplicate", message),
      alert("newer", ["body": ["type": "message", "senderId": "u1", "deliveryId": "d2"]]),
      alert("group", ["body": #"{"type":"message","groupId":"g1","deliveryId":"d3"}"#]),
      alert("group-newer", ["body": ["type": "message", "groupId": "g1", "deliveryId": "d4"]]),
      alert("social", ["body": ["type": "friend_request", "deliveryId": "d1"]]),
      alert("legacy", ["body": ["type": "message", "senderId": "u1"]]),
      alert("malformed", ["body": "{"]),
    ]
    #expect(PushCoordinator.viewedIdentifiers(in: requests, deliveryId: "d1") == ["direct", "duplicate"])
    #expect(PushCoordinator.viewedIdentifiers(in: requests, deliveryId: "d3") == ["group"])
    #expect(PushCoordinator.viewedIdentifiers(in: requests, deliveryId: "unknown").isEmpty)
  }

  @Test func readsPushSettings() throws {
    let settings = try BuildSettings.parse(infoDictionary: [
      "WhispAPIBaseURL": "https://a.example", "WhispEASProjectID": "9D685BE4-A82E-4A29-885F-4FBB76FB008C",
      "WhispAPNsEnvironment": "production",
    ]).get()
    #expect(settings.easProjectID == "9d685be4-a82e-4a29-885f-4fbb76fb008c")
    #expect(settings.apnsEnvironment == .production)
  }

  @Test func missingOrMalformedProjectSkipsPush() throws {
    let settings = try BuildSettings.parse(infoDictionary: [
      "WhispAPIBaseURL": "https://a.example", "WhispEASProjectID": "$(WHISP_EAS_PROJECT_ID)",
    ]).get()
    #expect(settings.easProjectID == nil)
    #expect(settings.apnsEnvironment == .development)
  }

  @Test func rejectsUnknownAPNsEnvironment() {
    #expect(
      BuildSettings.parse(infoDictionary: ["WhispAPIBaseURL": "https://a.example", "WhispAPNsEnvironment": "staging"])
        == .failure(.invalidSetting(key: "WhispAPNsEnvironment", value: "staging")))
  }

  @Test func bundledDebugBuildConfiguresPush() throws {
    let settings = try BuildSettings.parse(infoDictionary: Bundle.main.infoDictionary ?? [:]).get()
    #expect(settings.easProjectID != nil)
    #expect(settings.apnsEnvironment == .development)
  }

  /// iOS `userInfo` as Expo delivers it, through the real core parser.
  @Test func expoPayloadsBecomeTargets() throws {
    let whisp: [AnyHashable: Any] = [
      "aps": ["alert": ["title": "New whisp"]], "body": ["type": "message", "senderId": "u1", "deliveryId": "d1"],
    ]
    let group: [AnyHashable: Any] = ["body": ["type": "message", "senderId": "u1", "groupId": "g1"]]
    let request: [AnyHashable: Any] = ["body": ["type": "friend_request"]]
    #expect(try parseNotification(payload: #require(PushCoordinator.payload(whisp))) == .whisp(senderId: "u1", deliveryId: "d1"))
    #expect(try parseNotification(payload: #require(PushCoordinator.payload(group))) == .groupWhisp(groupId: "g1"))
    #expect(try parseNotification(payload: #require(PushCoordinator.payload(request))) == .friendRequest(requestId: nil))
    #expect(try parseNotification(payload: #require(PushCoordinator.payload(["aps": [:]]))) == nil)
  }
}

#if DEBUG
  @Suite struct DeveloperSignInTests {
    @Test func onlyLocalHostsWithDevelopmentTransport() {
      let local = BuildSettings(apiBaseURL: "http://localhost:3000", transportSecurity: .allowCleartextForDevelopment)
      #expect(DeveloperSignIn.isAvailable(local))
      #expect(
        DeveloperSignIn.isAvailable(
          BuildSettings(apiBaseURL: "http://192.168.1.20:3000", transportSecurity: .allowCleartextForDevelopment)))
      #expect(
        !DeveloperSignIn.isAvailable(
          BuildSettings(apiBaseURL: "http://localhost:3000", transportSecurity: .requireHttps)))
      #expect(
        !DeveloperSignIn.isAvailable(
          BuildSettings(apiBaseURL: "https://whisp.chat", transportSecurity: .allowCleartextForDevelopment)))
      #expect(
        !DeveloperSignIn.isAvailable(
          BuildSettings(apiBaseURL: "http://172.32.0.1", transportSecurity: .allowCleartextForDevelopment)))
    }

    @Test func readsTheLaunchArgument() {
      #expect(DeveloperSignIn.launchToken(arguments: ["app", "-WhispDevSessionToken", " abc.def "]) == "abc.def")
      #expect(DeveloperSignIn.launchToken(arguments: ["app", "-WhispDevSessionToken"]) == nil)
      #expect(DeveloperSignIn.launchToken(arguments: ["app"]) == nil)
    }

    @Test @MainActor func signsInWithASeededToken() async throws {
      let core = PreviewCore(storedSession: .signedOut, latency: .zero)
      let model = makeModel(core)
      await model.start()
      try await waitUntil { model.session == .signedOut }

      await model.signIn(devSessionToken: "  token.signature\n")

      try await waitUntil { model.account != nil }
      #expect(model.signInProblem == nil)
    }
  }
#endif
