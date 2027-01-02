#if DEBUG
  import Foundation
  import Synchronization
  import WhispCore

  /// In-memory stand-in for `WhispCore`, for previews, snapshot tests, and the
  /// Simulator demo (`-WhispDemo`). It behaves like the contract describes:
  /// listeners replay on subscribe, sends step through Compress (really
  /// compressed by `MediaCompressor`) to Sent, opened whisps are real files,
  /// and blocking drops the user from every snapshot.
  final class PreviewCore: WhispCoreProtocol {
    enum Behavior: Sendable {
      /// Everything succeeds with sample data.
      case working
      /// Network-backed calls throw `NotImplemented`.
      case notImplemented
    }

    private enum Stage: Sendable {
      case compress(kind: MediaKind, source: String, output: String)
      case encrypting
      case confirming
    }

    private struct State: Sendable {
      var session: SessionState = .unknown
      var stored: SessionState
      var inbox: [InboxItem]
      var histories: [String: FriendHistoryPage]
      var groupInbox: [String: [InboxItem]]
      var outbox: [OutboxItem]
      var friends: [Friend]
      var requests: [FriendRequest]
      var groups: [GroupSummary]
      var groupDetails: [String: GroupDetails]
      var directory: [UserSearchResult]
      var blocked: [BlockedUser]
      var safety: SafetyStatus
      var preferences = NotificationPreferences(messages: true, friendActivity: true, allowReplays: true)
      var replays: [ReplayableFriend] = []
      var devices: [RegisteredDevice]
      var stages: [String: Stage] = [:]
      var listeners: [UUID: Listener] = [:]
      /// Channels that were loaded once; like the core, only those replay.
      var loaded: Set<Channel> = []
      /// Groups whose inbox was loaded once; only those replay.
      var loadedGroupInboxes: Set<String> = []
    }

    private enum Listener: Sendable {
      case session(any SessionListener)
      case inbox(any InboxListener)
      case outbox(any OutboxListener)
      case friends(any FriendsListener)
      case requests(any FriendRequestsListener)
      case groups(any GroupsListener)
      case counts(any InboxCountsListener)
      case replays(any ReplaysListener)
      case groupInbox(groupId: String, any GroupInboxListener)
    }

    private let behavior: Behavior
    private let state: Mutex<State>
    private let workDirectory: URL
    private let latency: Duration
    /// Saved Discord profiles by user ID, in place of the sample ones.
    private let profiles: [String: DiscordProfile]

    init(
      behavior: Behavior = .working, storedSession: SessionState = .signedIn(account: PreviewData.account),
      friends: [Friend] = PreviewData.friends(), inbox: [InboxItem] = PreviewData.inbox(),
      outbox: [OutboxItem] = [], requests: [FriendRequest] = PreviewData.requests,
      groups: [GroupSummary] = PreviewData.groups(), safety: SafetyStatus = .allowed,
      latency: Duration = .milliseconds(450), profiles: [String: DiscordProfile] = [:],
      histories: [String: FriendHistoryPage] = [:]
    ) {
      self.behavior = behavior
      self.profiles = profiles
      self.latency = latency
      state = Mutex(
        State(
          stored: storedSession, inbox: inbox, histories: histories, groupInbox: groups.isEmpty ? [:] : PreviewData.groupInbox(),
          outbox: outbox, friends: friends, requests: requests, groups: groups,
          groupDetails: PreviewData.groupDetails, directory: PreviewData.directory, blocked: PreviewData.blocked,
          safety: safety, devices: PreviewData.devices()))
      workDirectory = URL.temporaryDirectory.appending(path: "preview-core-\(UUID().uuidString)", directoryHint: .isDirectory)
    }

    // MARK: Session

    func sessionState() -> SessionState { state.withLock { $0.session } }

    func restoreSession() async throws -> SessionState {
      try await Task.sleep(for: latency)
      let session = state.withLock { state in
        state.session = state.stored
        return state.session
      }
      publishSession()
      return session
    }

    func beginSignIn(provider: AuthProvider) async throws -> SignInRequest {
      try await Task.sleep(for: latency)
      throw CoreError.NotImplemented(operation: "begin_sign_in")
    }

    func completeSignIn(callbackUrl: String) async throws -> Account {
      throw CoreError.NotImplemented(operation: "complete_sign_in")
    }

    func signInWithDevSession(sessionToken: String) async throws -> Account {
      try await Task.sleep(for: latency)
      guard sessionToken.contains(".") else {
        throw CoreError.SignInFailed(reason: "The server did not recognize that session.")
      }
      state.withLock { $0.session = .signedIn(account: PreviewData.account) }
      publishSession()
      return PreviewData.account
    }

    func currentAccount() async throws -> Account {
      guard case .signedIn(let account) = sessionState() else { throw CoreError.NotSignedIn }
      return account
    }

    func signOut() async throws {
      state.withLock { $0.session = .signedOut }
      publishSession()
    }

    func deleteAccount() async throws {
      try await network("delete_account")
      state.withLock { $0.session = .signedOut }
      publishSession()
    }

    // MARK: Device

    func prepareDevice() async throws -> DeviceInfo {
      try requireWorking("prepare_device")
      return DeviceInfo(deviceId: "dev-1")
    }

    func reshareSentKeys() async throws -> UInt32 {
      try requireWorking("reshare_sent_keys")
      return 0
    }

    func checkAppVersion() async throws -> AppUpdatePolicy { .supported }

    func devices() async throws -> [RegisteredDevice] {
      try await network("devices")
      return state.withLock { $0.devices }
    }

    func revokeDevice(deviceId: String) async throws {
      try await network("revoke_device")
      try state.withLock { state in
        guard state.devices.first(where: { $0.id == deviceId })?.isCurrent != true else {
          throw CoreError.InvalidInput(field: "device_id", requirement: "must not be this device")
        }
        state.devices.removeAll { $0.id == deviceId }
      }
    }

    func encryptionResetPreview() async throws -> EncryptionResetPreview {
      let unsent = state.withLock { state in
        state.outbox.count { if case .sent = $0.status { false } else { true } }
      }
      return EncryptionResetPreview(deviceId: "dev-1", unsentWhisps: UInt32(unsent))
    }

    func resetEncryption(confirmedDeviceId: String?) async throws -> DeviceInfo {
      try await network("reset_encryption")
      state.withLock { state in
        state.outbox.removeAll { if case .sent = $0.status { false } else { true } }
      }
      publishOutbox()
      return DeviceInfo(deviceId: "dev-new")
    }

    // MARK: Profile

    func discordProfile(userId: String) async throws -> DiscordProfile {
      try await network("discord_profile")
      return profiles[userId] ?? PreviewData.profile(for: userId, name: name(of: userId))
    }

    func refreshDiscordProfile(userId: String, mode: ProfileRefresh) async throws -> DiscordProfile {
      try await network("refresh_discord_profile")
      return profiles[userId] ?? PreviewData.profile(for: userId, name: name(of: userId))
    }

    // MARK: Friends

    func cachedFriendHistory(friendId: String) -> FriendHistoryPage? { nil }
    func refreshFriendHistory(friendId: String, filter: HistoryFilter, previous: FriendHistoryPage) async throws -> FriendHistoryPage { previous }
    func historyMedia(friendId: String, page: FriendHistoryPage) async throws -> FriendHistoryPage { page }
    func friendHistory(friendId: String, filter: HistoryFilter, cursor: String?) async throws -> FriendHistoryPage {
      try await network("friend_history")
      let page = state.withLock { $0.histories[friendId] } ?? PreviewData.history()
      return page.filtered(by: filter)
    }

    func friends() async throws -> [Friend] {
      try await network("friends")
      publish(.friends)
      return state.withLock { $0.friends }
    }

    func searchUsers(query: String) async throws -> [UserSearchResult] {
      try await network("search_users")
      let trimmed = query.trimmingCharacters(in: .whitespaces).lowercased()
      return state.withLock { state in
        state.directory.filter {
          $0.name.lowercased().hasPrefix(trimmed) || $0.name.split(separator: " ").first?.lowercased() == trimmed
        }
      }
    }

    func friendRequests() async throws -> [FriendRequest] {
      try await network("friend_requests")
      publish(.requests)
      return state.withLock { $0.requests }
    }

    func sendFriendRequest(userId: String) async throws {
      try await network("send_friend_request")
      state.withLock { state in
        if let index = state.directory.firstIndex(where: { $0.id == userId }), state.directory[index].relationship == .none {
          state.directory[index].relationship = .requestPending
        }
      }
    }

    func acceptFriendRequest(requestId: String) async throws {
      try await network("accept_friend_request")
      state.withLock { state in
        guard let request = state.requests.first(where: { $0.requestId == requestId }) else { return }
        state.requests.removeAll { $0.requestId == requestId }
        state.friends.append(Friend(id: request.fromUserId, name: request.fromName, imageUrl: nil, streak: 0))
      }
      publish(.requests, .friends)
    }

    func declineFriendRequest(requestId: String) async throws {
      try await network("decline_friend_request")
      state.withLock { $0.requests.removeAll { $0.requestId == requestId } }
      publish(.requests)
    }

    func removeFriend(friendId: String) async throws {
      try await network("remove_friend")
      state.withLock { $0.friends.removeAll { $0.id == friendId } }
      publish(.friends)
    }

    // MARK: Groups

    func groups() async throws -> [GroupSummary] {
      try await network("groups")
      publish(.groups)
      return state.withLock { $0.groups }
    }

    func group(groupId: String) async throws -> GroupDetails {
      try await network("group")
      guard let details = state.withLock({ $0.groupDetails[groupId] }) else { throw CoreError.NotFound(what: "group") }
      return details
    }

    func createGroup(name: String, memberIds: [String]) async throws -> String {
      try await network("create_group")
      let id = "g-\(UUID().uuidString.prefix(8).lowercased())"
      state.withLock { state in
        let members = [GroupMember(id: "u-me", name: PreviewData.account.name, imageUrl: nil, discordId: nil)]
          + memberIds.map { id in
            GroupMember(id: id, name: state.friends.first { $0.id == id }?.name ?? "Friend", imageUrl: nil, discordId: nil)
          }
        state.groupDetails[id] = GroupDetails(id: id, name: name, createdById: "u-me", members: members)
        state.groups.insert(
          GroupSummary(
            id: id, name: name, memberCount: UInt32(members.count),
            memberAvatars: members.map { GroupMemberAvatar(userId: $0.id, imageUrl: nil) }, lastMessageAt: nil,
            lastSentByMe: false, unreadCount: 0), at: 0)
      }
      return id
    }

    func addGroupMembers(groupId: String, userIds: [String]) async throws {
      try await network("add_group_members")
      state.withLock { state in
        guard var details = state.groupDetails[groupId] else { return }
        for id in userIds where !details.members.contains(where: { $0.id == id }) {
          details.members.append(
            GroupMember(id: id, name: state.friends.first { $0.id == id }?.name ?? "Friend", imageUrl: nil, discordId: nil))
        }
        state.groupDetails[groupId] = details
        if let index = state.groups.firstIndex(where: { $0.id == groupId }) {
          state.groups[index].memberCount = UInt32(details.members.count)
        }
      }
      publish(.groups)
    }

    func renameGroup(groupId: String, name: String) async throws {
      try await network("rename_group")
      state.withLock { state in
        state.groupDetails[groupId]?.name = name
        if let index = state.groups.firstIndex(where: { $0.id == groupId }) { state.groups[index].name = name }
      }
      publish(.groups)
    }

    func leaveGroup(groupId: String) async throws {
      try await network("leave_group")
      state.withLock { state in
        state.groups.removeAll { $0.id == groupId }
        state.groupDetails[groupId] = nil
        state.groupInbox[groupId] = nil
      }
      publish(.groups)
      publishGroupInboxes()
    }

    func groupInbox(groupId: String) async throws -> [InboxItem] {
      try await network("group_inbox")
      let items = state.withLock { state in
        state.loadedGroupInboxes.insert(groupId)
        return state.groupInbox[groupId] ?? []
      }
      publishGroupInboxes()
      return items
    }

    func groupHistory(groupId: String) async throws -> [GroupHistoryEntry] {
      try await network("group_history")
      return []
    }

    func subscribeGroupInbox(groupId: String, listener: any GroupInboxListener) throws -> Subscription {
      guard !groupId.isEmpty else { throw CoreError.InvalidInput(field: "group_id", requirement: "must not be empty") }
      return subscribe(.groupInbox(groupId: groupId, listener))
    }

    // MARK: Encryption

    func conversationEncryption(target: ConversationTarget) async throws -> ConversationEncryption {
      try await network("conversation_encryption")
      return PreviewData.encryption[target] ?? .postQuantum
    }

    func enqueueGroupSend(request: GroupSendRequest) async throws -> String {
      try await enqueue(
        source: request.sourcePath, kind: request.mediaKind, recipients: [], groupId: request.groupId)
    }

    // MARK: Safety

    func safetyStatus() async throws -> SafetyStatus {
      try await network("safety_status")
      return state.withLock { $0.safety }
    }

    func acceptContentPolicy() async throws {
      try await network("accept_content_policy")
      state.withLock { $0.safety = .allowed }
    }

    func blockedUsers() async throws -> [BlockedUser] {
      try await network("blocked_users")
      return state.withLock { $0.blocked }
    }

    func blockUser(userId: String) async throws {
      try await network("block_user")
      state.withLock { state in
        let name = state.friends.first { $0.id == userId }?.name
          ?? state.requests.first { $0.fromUserId == userId }?.fromName ?? "Someone"
        if !state.blocked.contains(where: { $0.id == userId }) {
          state.blocked.append(BlockedUser(id: userId, name: name, imageUrl: nil))
        }
        state.friends.removeAll { $0.id == userId }
        state.requests.removeAll { $0.fromUserId == userId }
        state.inbox.removeAll { $0.senderId == userId }
        for key in state.groupInbox.keys { state.groupInbox[key]?.removeAll { $0.senderId == userId } }
      }
      publish(.friends, .requests, .inbox)
      publishGroupInboxes()
    }

    func unblockUser(userId: String) async throws {
      try await network("unblock_user")
      state.withLock { $0.blocked.removeAll { $0.id == userId } }
    }

    func reportUser(report: ReportRequest) async throws {
      try await network("report_user")
    }

    // MARK: Push

    func registerPushToken(registration: PushRegistration) async throws -> String {
      try await network("register_push_token")
      return "ExponentPushToken[preview]"
    }

    func unregisterPushToken(expoPushToken: String) async throws {
      try await network("unregister_push_token")
    }

    func notificationPreferences() async throws -> NotificationPreferences {
      try await network("notification_preferences")
      return state.withLock { $0.preferences }
    }

    func setNotificationPreferences(preferences: NotificationPreferences) async throws {
      try await network("set_notification_preferences")
      state.withLock { $0.preferences = preferences }
    }

    func refreshForNotification(target: NotificationTarget) async throws {
      try await network("refresh_for_notification")
      publish(.inbox, .groups, .friends, .requests)
    }

    // MARK: Inbox

    func refreshInbox() async throws -> [InboxItem] {
      try await network("refresh_inbox")
      publish(.inbox, .friends)
      publishGroupInboxes()
      return state.withLock { $0.inbox }
    }

    /// Previews and the demo runtime have nothing arriving to poll for.
    func startLiveUpdates() async -> Subscription { PreviewSubscription {} }

    func inboxCounts() -> InboxCounts {
      state.withLock { Self.counts($0) }
    }

    func sentWhisps() async throws -> [SentWhisp] {
      try await network("sent_whisps")
      return []
    }

    func openWhisp(deliveryId: String) async throws -> OpenedWhisp {
      try requireWorking("open_whisp")
      try await Task.sleep(for: latency * 2)
      let item = state.withLock { state in
        state.inbox.first { $0.deliveryId == deliveryId }
          ?? state.groupInbox.values.joined().first { $0.deliveryId == deliveryId }
      }
      guard let item else { throw CoreError.NotFound(what: "delivery \(deliveryId)") }
      let directory = workDirectory.appending(path: "plaintext", directoryHint: .isDirectory)
      try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
      let seed = Int(deliveryId.unicodeScalars.reduce(0) { $0 &+ $1.value })
      switch item.mediaKind {
      case .video:
        let file = directory.appending(path: "\(deliveryId).mp4")
        try await SampleArtwork.writeVideo(to: file, seed: seed)
        return OpenedWhisp(
          deliveryId: deliveryId, messageId: item.messageId, senderId: item.senderId, mediaKind: .video,
          plaintextPath: file.path(percentEncoded: false), durationMs: UInt64(SampleArtwork.videoDuration * 1000),
          groupId: item.groupId)
      case .photo, nil:
        guard let data = await MainActor.run(body: { SampleArtwork.photo(seed: seed) }) else {
          throw CoreError.Storage(operation: "render sample", reason: "rendering failed")
        }
        let file = directory.appending(path: "\(deliveryId).jpg")
        try data.write(to: file, options: .atomic)
        return OpenedWhisp(
          deliveryId: deliveryId, messageId: item.messageId, senderId: item.senderId, mediaKind: .photo,
          plaintextPath: file.path(percentEncoded: false), groupId: item.groupId)
      }
    }

    func confirmUnviewed(deliveryId: String) async throws {
      try await network("confirm_unviewed")
    }

    func acknowledgeViewed(deliveryId: String) async throws {
      state.withLock { state in
        if let item = state.inbox.first(where: { $0.deliveryId == deliveryId }),
          let index = state.friends.firstIndex(where: { $0.id == item.senderId }), state.friends[index].unreadCount > 0
        {
          if let receipt = state.histories[item.senderId]?.entries.firstIndex(where: { $0.id == deliveryId }) {
            state.histories[item.senderId]?.entries[receipt].openedAt = AppClock.now
          }
          state.friends[index].unreadCount -= 1
          if state.friends[index].unreadCount == 0, case .received(let kind, let at, true, _)? = state.friends[index].activity {
            state.friends[index].activity = .received(mediaKind: kind, at: at, unread: false, replayed: false)
          }
        }
        state.inbox.removeAll { $0.deliveryId == deliveryId }
        for (groupId, items) in state.groupInbox where items.contains(where: { $0.deliveryId == deliveryId }) {
          state.groupInbox[groupId]?.removeAll { $0.deliveryId == deliveryId }
          if let index = state.groups.firstIndex(where: { $0.id == groupId }), state.groups[index].unreadCount > 0 {
            state.groups[index].unreadCount -= 1
          }
        }
      }
      publish(.inbox, .groups, .friends)
      publishGroupInboxes()
    }

    func releaseWhisp(deliveryId: String) async throws {
      for ext in ["jpg", "mp4"] {
        let file = workDirectory.appending(path: "plaintext/\(deliveryId).\(ext)")
        if FileManager.default.fileExists(atPath: file.path(percentEncoded: false)) {
          try FileManager.default.removeItem(at: file)
        }
      }
    }

    func purgePlaintext() throws {}

    // MARK: Sending

    func enqueueSend(request: SendRequest) async throws -> String {
      try await enqueue(source: request.sourcePath, kind: request.mediaKind, recipients: request.recipientIds, groupId: nil)
    }

    private func enqueue(source sourcePath: String, kind: MediaKind, recipients: [String], groupId: String?) async throws
      -> String
    {
      try requireWorking("enqueue_send")
      let jobId = UUID().uuidString.lowercased()
      let jobDirectory = workDirectory.appending(path: "jobs/\(jobId)", directoryHint: .isDirectory)
      try FileManager.default.createDirectory(at: jobDirectory, withIntermediateDirectories: true)
      let source = jobDirectory.appending(path: "source")
      try FileManager.default.copyItem(at: URL(fileURLWithPath: sourcePath), to: source)
      let item = OutboxItem(
        jobId: jobId, mediaKind: kind, recipientIds: recipients, createdAt: .now, status: .sending(lastError: nil),
        groupId: groupId)
      let output = jobDirectory.appending(path: kind == .photo ? "compressed.jpg" : "compressed.mp4")
      state.withLock { state in
        state.outbox.insert(item, at: 0)
        state.stages[jobId] = .compress(
          kind: kind, source: source.path(percentEncoded: false), output: output.path(percentEncoded: false))
      }
      publishOutbox()
      return jobId
    }

    func outbox() async throws -> [OutboxItem] {
      try requireWorking("outbox")
      publishOutbox()
      return state.withLock { $0.outbox }
    }

    func advanceSend(jobId: String) async throws -> SendStep {
      try requireWorking("advance_send")
      guard let stage = state.withLock({ $0.stages[jobId] }) else { throw CoreError.NotFound(what: "send job \(jobId)") }
      switch stage {
      case .compress(let kind, let source, let output):
        if FileManager.default.fileExists(atPath: output) {
          state.withLock { $0.stages[jobId] = .encrypting }
          return .continue
        }
        return .compress(mediaKind: kind, sourcePath: source, outputPath: output)
      case .encrypting:
        try await Task.sleep(for: latency * 3)
        state.withLock { $0.stages[jobId] = .confirming }
        return .continue
      case .confirming:
        setStatus(.sent, for: jobId)
        state.withLock { $0.stages[jobId] = nil }
        return .sent
      }
    }

    func reportSendInterruption(jobId: String, reason: SendInterruption) async throws -> SendStep {
      let text = "Sending paused (\(reason)). Retry to continue."
      setStatus(.blocked(reason: text, failure: .unknown), for: jobId)
      return .blocked(reason: text)
    }

    func recordTransferResult(transferTag: String, outcome: TransferOutcome) throws {}

    func retrySend(jobId: String) async throws {
      setStatus(.sending(lastError: nil), for: jobId)
    }

    func dismissSend(jobId: String) async throws {
      state.withLock { $0.outbox.removeAll { $0.jobId == jobId } }
      publishOutbox()
    }

    // MARK: Subscriptions

    func subscribeSession(listener: any SessionListener) -> Subscription {
      subscribe(.session(listener))
    }

    func subscribeInbox(listener: any InboxListener) -> Subscription {
      subscribe(.inbox(listener))
    }

    func subscribeOutbox(listener: any OutboxListener) -> Subscription {
      subscribe(.outbox(listener))
    }

    func subscribeFriends(listener: any FriendsListener) -> Subscription {
      subscribe(.friends(listener))
    }

    func subscribeFriendRequests(listener: any FriendRequestsListener) -> Subscription {
      subscribe(.requests(listener))
    }

    func subscribeGroups(listener: any GroupsListener) -> Subscription {
      subscribe(.groups(listener))
    }

    func subscribeInboxCounts(listener: any InboxCountsListener) -> Subscription {
      subscribe(.counts(listener))
    }

    func replayableFriends() -> [ReplayableFriend] {
      state.withLock { $0.replays }
    }

    func subscribeReplays(listener: any ReplaysListener) -> Subscription {
      subscribe(.replays(listener))
    }

    func armReplay(senderId: String) throws -> Bool {
      let updated: (Bool, [ReplayableFriend], [any ReplaysListener]) = state.withLock { state in
        guard let index = state.replays.firstIndex(where: { $0.senderId == senderId }) else {
          return (false, state.replays, [])
        }
        state.replays[index].loaded = true
        let listeners = state.listeners.values.compactMap { listener -> (any ReplaysListener)? in
          if case .replays(let l) = listener { l } else { nil }
        }
        return (true, state.replays, listeners)
      }
      for listener in updated.2 { listener.onReplaysChanged(items: updated.1) }
      return updated.0
    }

    func openReplay(senderId: String) async throws -> [OpenedWhisp] {
      try await network("open_replay")
      throw CoreError.NotFound(what: "Replay window")
    }

    // MARK: Helpers

    private enum Channel: Hashable, Sendable { case inbox, friends, requests, groups }

    private func subscribe(_ listener: Listener) -> Subscription {
      let id = UUID()
      let snapshot = state.withLock { state in
        state.listeners[id] = listener
        return state
      }
      Self.deliver(listener, snapshot)
      return PreviewSubscription { [weak self] in self?.unsubscribe(id) }
    }

    /// Replays the current value of `listener`'s channel.
    private static func deliver(_ listener: Listener, _ state: State) {
      switch listener {
      case .session(let listener): listener.onSessionChanged(state: state.session)
      case .outbox(let listener): listener.onOutboxChanged(items: state.outbox)
      case .inbox(let listener) where state.loaded.contains(.inbox): listener.onInboxChanged(items: state.inbox)
      case .friends(let listener) where state.loaded.contains(.friends):
        listener.onFriendsChanged(friends: state.friends)
      case .requests(let listener) where state.loaded.contains(.requests):
        listener.onFriendRequestsChanged(requests: state.requests)
      case .groups(let listener) where state.loaded.contains(.groups): listener.onGroupsChanged(groups: state.groups)
      case .counts(let listener) where !state.loaded.isEmpty: listener.onInboxCountsChanged(counts: counts(state))
      case .replays(let listener): listener.onReplaysChanged(items: state.replays)
      case .groupInbox(let groupId, let listener) where state.loadedGroupInboxes.contains(groupId):
        listener.onGroupInboxChanged(items: state.groupInbox[groupId] ?? [])
      case .inbox, .friends, .requests, .groups, .counts, .groupInbox: break
      }
    }

    private static func counts(_ state: State) -> InboxCounts {
      InboxCounts(
        directUnread: UInt32(state.inbox.count), groupUnread: state.groups.reduce(0) { $0 + $1.unreadCount },
        friendRequests: UInt32(state.requests.count))
    }

    private func unsubscribe(_ id: UUID) {
      state.withLock { $0.listeners[id] = nil }
    }

    private func requireWorking(_ operation: String) throws {
      if behavior == .notImplemented { throw CoreError.NotImplemented(operation: operation) }
    }

    private func network(_ operation: String) async throws {
      try await Task.sleep(for: latency)
      try requireWorking(operation)
    }

    private func name(of userId: String) -> String {
      if userId == PreviewData.account.id { return PreviewData.account.name }
      return state.withLock { $0.friends.first { $0.id == userId }?.name } ?? "Friend"
    }

    private func setStatus(_ status: OutboxStatus, for jobId: String) {
      state.withLock { state in
        if let index = state.outbox.firstIndex(where: { $0.jobId == jobId }) {
          state.outbox[index].status = status
        }
      }
      publishOutbox()
    }

    private func publishSession() {
      publishMatching { if case .session = $0 { true } else { false } }
    }

    private func publishOutbox() {
      publishMatching { if case .outbox = $0 { true } else { false } }
    }

    private func publish(_ channels: Channel...) {
      state.withLock { $0.loaded.formUnion(channels) }
      publishMatching { listener in
        switch listener {
        case .inbox: channels.contains(.inbox)
        case .friends: channels.contains(.friends)
        case .requests: channels.contains(.requests)
        case .groups: channels.contains(.groups)
        case .counts: true
        case .session, .outbox, .groupInbox, .replays: false
        }
      }
    }

    private func publishGroupInboxes() {
      publishMatching { if case .groupInbox = $0 { true } else { false } }
    }

    private func publishMatching(_ matches: (Listener) -> Bool) {
      let (snapshot, listeners) = state.withLock { ($0, Array($0.listeners.values)) }
      for listener in listeners where matches(listener) { Self.deliver(listener, snapshot) }
    }
  }

  private final class PreviewSubscription: Subscription, @unchecked Sendable {
    private let onCancel: @Sendable () -> Void

    init(onCancel: @escaping @Sendable () -> Void) {
      self.onCancel = onCancel
      super.init(noHandle: Subscription.NoHandle())
    }

    required init(unsafeFromHandle handle: UInt64) {
      onCancel = {}
      super.init(unsafeFromHandle: handle)
    }

    override func cancel() { onCancel() }
  }

  /// Runs send jobs in-process with no OS scheduling or transfers.
  final class InProcessSends: SendScheduling {
    private let runner: SendRunner

    init(core: any WhispCoreProtocol) {
      runner = SendRunner(
        core: core,
        compress: { kind, source, output in try await MediaCompressor.compress(kind, from: source, to: output) },
        startTransfer: { _ in })
    }

    @MainActor
    func runNow(jobIds: [String]?) {
      let runner = runner
      Task { _ = await runner.run(jobIds: jobIds) }
    }
  }
#endif
