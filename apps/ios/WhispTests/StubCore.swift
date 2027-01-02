import Foundation
import Synchronization
import WhispCore

/// A core where every call throws `NotImplemented` unless a subclass
/// overrides it. Tests override only what they exercise.
class StubCore: WhispCoreProtocol, @unchecked Sendable {
  func stub(_ operation: String) -> CoreError { .NotImplemented(operation: operation) }

  func sessionState() -> SessionState { .signedOut }
  func subscribeSession(listener: any SessionListener) -> Subscription { Subscription(noHandle: .init()) }
  func subscribeOutbox(listener: any OutboxListener) -> Subscription { Subscription(noHandle: .init()) }
  func subscribeInbox(listener: any InboxListener) -> Subscription { Subscription(noHandle: .init()) }
  func subscribeFriends(listener: any FriendsListener) -> Subscription { Subscription(noHandle: .init()) }
  func subscribeFriendRequests(listener: any FriendRequestsListener) -> Subscription { Subscription(noHandle: .init()) }
  func subscribeGroups(listener: any GroupsListener) -> Subscription { Subscription(noHandle: .init()) }
  func subscribeInboxCounts(listener: any InboxCountsListener) -> Subscription { Subscription(noHandle: .init()) }
  func replayableFriends() -> [ReplayableFriend] { [] }
  func subscribeReplays(listener: any ReplaysListener) -> Subscription { Subscription(noHandle: .init()) }
  func armReplay(senderId: String) throws -> Bool { false }
  func openReplay(senderId: String) async throws -> [OpenedWhisp] { throw stub("open_replay") }
  func restoreSession() async throws -> SessionState { throw stub("restore_session") }
  func beginSignIn(provider: AuthProvider) async throws -> SignInRequest { throw stub("begin_sign_in") }
  func completeSignIn(callbackUrl: String) async throws -> Account { throw stub("complete_sign_in") }
  func signInWithDevSession(sessionToken: String) async throws -> Account { throw stub("sign_in_with_dev_session") }
  func currentAccount() async throws -> Account { throw stub("current_account") }
  func signOut() async throws {}
  func prepareDevice() async throws -> DeviceInfo { throw stub("prepare_device") }
  func reshareSentKeys() async throws -> UInt32 { throw stub("reshare_sent_keys") }
  func checkAppVersion() async throws -> AppUpdatePolicy { .supported }
  func devices() async throws -> [RegisteredDevice] { throw stub("devices") }
  func revokeDevice(deviceId: String) async throws { throw stub("revoke_device") }
  func encryptionResetPreview() async throws -> EncryptionResetPreview { throw stub("encryption_reset_preview") }
  func resetEncryption(confirmedDeviceId: String?) async throws -> DeviceInfo { throw stub("reset_encryption") }
  func deleteAccount() async throws { throw stub("delete_account") }
  func discordProfile(userId: String) async throws -> DiscordProfile { throw stub("discord_profile") }
  func refreshDiscordProfile(userId: String, mode: ProfileRefresh) async throws -> DiscordProfile {
    throw stub("refresh_discord_profile")
  }
  func cachedFriendHistory(friendId: String) -> FriendHistoryPage? { nil }
  func refreshFriendHistory(friendId: String, filter: HistoryFilter, previous: FriendHistoryPage) async throws -> FriendHistoryPage { previous }
  func historyMedia(friendId: String, page: FriendHistoryPage) async throws -> FriendHistoryPage { page }
  func friendHistory(friendId: String, filter: HistoryFilter, cursor: String?) async throws -> FriendHistoryPage {
    throw stub("friendHistory")
  }
  func friends() async throws -> [Friend] { throw stub("friends") }
  func searchUsers(query: String) async throws -> [UserSearchResult] { throw stub("search_users") }
  func friendRequests() async throws -> [FriendRequest] { throw stub("friend_requests") }
  func sendFriendRequest(userId: String) async throws { throw stub("send_friend_request") }
  func acceptFriendRequest(requestId: String) async throws { throw stub("accept_friend_request") }
  func declineFriendRequest(requestId: String) async throws { throw stub("decline_friend_request") }
  func removeFriend(friendId: String) async throws { throw stub("remove_friend") }
  func groups() async throws -> [GroupSummary] { throw stub("groups") }
  func group(groupId: String) async throws -> GroupDetails { throw stub("group") }
  func createGroup(name: String, memberIds: [String]) async throws -> String { throw stub("create_group") }
  func addGroupMembers(groupId: String, userIds: [String]) async throws { throw stub("add_group_members") }
  func renameGroup(groupId: String, name: String) async throws { throw stub("rename_group") }
  func leaveGroup(groupId: String) async throws { throw stub("leave_group") }
  func groupInbox(groupId: String) async throws -> [InboxItem] { throw stub("group_inbox") }
  func groupHistory(groupId: String) async throws -> [GroupHistoryEntry] { [] }
  func enqueueGroupSend(request: GroupSendRequest) async throws -> String { throw stub("enqueue_group_send") }
  func safetyStatus() async throws -> SafetyStatus { throw stub("safety_status") }
  func acceptContentPolicy() async throws { throw stub("accept_content_policy") }
  func blockedUsers() async throws -> [BlockedUser] { throw stub("blocked_users") }
  func subscribeGroupInbox(groupId: String, listener: any GroupInboxListener) throws -> Subscription {
    Subscription(noHandle: .init())
  }
  func conversationEncryption(target: ConversationTarget) async throws -> ConversationEncryption {
    throw stub("conversation_encryption")
  }
  func blockUser(userId: String) async throws { throw stub("block_user") }
  func unblockUser(userId: String) async throws { throw stub("unblock_user") }
  func reportUser(report: ReportRequest) async throws { throw stub("report_user") }
  func registerPushToken(registration: PushRegistration) async throws -> String { throw stub("register_push_token") }
  func unregisterPushToken(expoPushToken: String) async throws { throw stub("unregister_push_token") }
  func notificationPreferences() async throws -> NotificationPreferences { throw stub("notification_preferences") }
  func setNotificationPreferences(preferences: NotificationPreferences) async throws {
    throw stub("set_notification_preferences")
  }
  func refreshForNotification(target: NotificationTarget) async throws { throw stub("refresh_for_notification") }
  func inboxCounts() -> InboxCounts { InboxCounts(directUnread: 0, groupUnread: 0, friendRequests: 0) }
  func sentWhisps() async throws -> [SentWhisp] { throw stub("sent_whisps") }
  func enqueueSend(request: SendRequest) async throws -> String { throw stub("enqueue_send") }
  func outbox() async throws -> [OutboxItem] { throw stub("outbox") }
  func retrySend(jobId: String) async throws { throw stub("retry_send") }
  func dismissSend(jobId: String) async throws { throw stub("dismiss_send") }
  func advanceSend(jobId: String) async throws -> SendStep { throw stub("advance_send") }
  func reportSendInterruption(jobId: String, reason: SendInterruption) async throws -> SendStep {
    throw stub("report_send_interruption")
  }
  func recordTransferResult(transferTag: String, outcome: TransferOutcome) throws {}
  func refreshInbox() async throws -> [InboxItem] { throw stub("refresh_inbox") }
  func startLiveUpdates() async -> Subscription { Subscription(noHandle: .init()) }
  func openWhisp(deliveryId: String) async throws -> OpenedWhisp { throw stub("open_whisp") }
  func acknowledgeViewed(deliveryId: String) async throws { throw stub("acknowledge_viewed") }
  func releaseWhisp(deliveryId: String) async throws {}
  func confirmUnviewed(deliveryId: String) async throws {}
  func purgePlaintext() throws {}
}

/// Returns scripted `advanceSend` results, then `NotImplemented`.
final class ScriptedCore: StubCore, @unchecked Sendable {
  private let steps: Mutex<[Result<SendStep, CoreError>]>
  private let recorded = Mutex<[SendInterruption]>([])
  private let interruptionStep: SendStep
  private let restore: Result<SessionState, CoreError>
  private let counts = Mutex((purges: 0, restores: 0))

  init(
    steps: [Result<SendStep, CoreError>], interruptionStep: SendStep = .blocked(reason: "interrupted"),
    restore: Result<SessionState, CoreError> = .success(.signedOut)
  ) {
    self.steps = Mutex(steps)
    self.interruptionStep = interruptionStep
    self.restore = restore
  }

  var interruptions: [SendInterruption] { recorded.withLock { $0 } }
  var purges: Int { counts.withLock { $0.purges } }
  var restores: Int { counts.withLock { $0.restores } }

  override func advanceSend(jobId: String) async throws -> SendStep {
    let next = steps.withLock { $0.isEmpty ? nil : $0.removeFirst() }
    guard let next else { throw stub("advance_send") }
    return try next.get()
  }

  override func reportSendInterruption(jobId: String, reason: SendInterruption) async throws -> SendStep {
    recorded.withLock { $0.append(reason) }
    return interruptionStep
  }

  override func purgePlaintext() throws { counts.withLock { $0.purges += 1 } }

  override func restoreSession() async throws -> SessionState {
    counts.withLock { $0.restores += 1 }
    return try restore.get()
  }
}

/// Scripted safety answers for `SendGate`.
final class SafetyCore: StubCore, @unchecked Sendable {
  private let statuses: Mutex<[Result<SafetyStatus, CoreError>]>
  private let accepts = Mutex(0)
  private let acceptResult: Result<Void, CoreError>

  init(_ statuses: [Result<SafetyStatus, CoreError>], accept: Result<Void, CoreError> = .success(())) {
    self.statuses = Mutex(statuses)
    acceptResult = accept
  }

  var acceptCount: Int { accepts.withLock { $0 } }

  override func safetyStatus() async throws -> SafetyStatus {
    let next = statuses.withLock { $0.isEmpty ? nil : $0.removeFirst() }
    guard let next else { throw stub("safety_status") }
    return try next.get()
  }

  override func acceptContentPolicy() async throws {
    accepts.withLock { $0 += 1 }
    try acceptResult.get()
  }
}

/// `openWhisp` waits until the test resolves that delivery, so tests can
/// finish opens in any order. Records acknowledgements and releases.
final class GatedOpenCore: StubCore, @unchecked Sendable {
  private let beforeClaim: @Sendable () async throws -> Void

  init(beforeClaim: @escaping @Sendable () async throws -> Void = {}) {
    self.beforeClaim = beforeClaim
  }

  private struct State {
    var pending: [String: CheckedContinuation<OpenedWhisp, any Error>] = [:]
    var acknowledged: [String] = []
    var released: [String] = []
  }

  private let state = Mutex(State())

  var pendingOpens: Set<String> { state.withLock { Set($0.pending.keys) } }
  var acknowledged: [String] { state.withLock { $0.acknowledged } }
  var released: [String] { state.withLock { $0.released } }

  /// Finishes the open of `deliveryId` with a video at a placeholder path.
  func resolve(_ deliveryId: String) {
    let continuation = state.withLock { $0.pending.removeValue(forKey: deliveryId) }
    continuation?.resume(
      returning: OpenedWhisp(
        deliveryId: deliveryId, messageId: "m-\(deliveryId)", senderId: "u-maya", mediaKind: .video,
        plaintextPath: "/dev/null/\(deliveryId).mp4", durationMs: 1000, groupId: nil))
  }

  /// Fails the open of `deliveryId` as a dropped connection does.
  func fail(_ deliveryId: String) {
    let continuation = state.withLock { $0.pending.removeValue(forKey: deliveryId) }
    continuation?.resume(throwing: CoreError.Network(reason: "offline"))
  }

  override func openWhisp(deliveryId: String) async throws -> OpenedWhisp {
    try await withCheckedThrowingContinuation { continuation in
      state.withLock { $0.pending[deliveryId] = continuation }
    }
  }

  override func acknowledgeViewed(deliveryId: String) async throws {
    state.withLock { $0.acknowledged.append(deliveryId) }
  }

  override func releaseWhisp(deliveryId: String) async throws {
    state.withLock { $0.released.append(deliveryId) }
  }

  /// Deliveries another device of the account viewed meanwhile.
  let viewedElsewhere = Mutex(Set<String>())

  override func confirmUnviewed(deliveryId: String) async throws {
    try await beforeClaim()
    guard viewedElsewhere.withLock({ $0.contains(deliveryId) }) else { return }
    state.withLock { $0.released.append(deliveryId) }
    throw CoreError.Server(
      operation: "Opening this whisp", status: 412, reason: "already viewed", failure: .alreadyViewed)
  }
}
