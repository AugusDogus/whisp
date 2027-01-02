package whisp.chat.testing

import whisp.chat.core.Account
import whisp.chat.core.AppUpdatePolicy
import whisp.chat.core.AuthProvider
import whisp.chat.core.BlockedUser
import whisp.chat.core.ConversationEncryption
import whisp.chat.core.ConversationTarget
import whisp.chat.core.CoreException
import whisp.chat.core.DeviceInfo
import whisp.chat.core.DiscordProfile
import whisp.chat.core.EncryptionResetPreview
import whisp.chat.core.Friend
import whisp.chat.core.FriendHistoryPage
import whisp.chat.core.FriendRequest
import whisp.chat.core.FriendRequestsListener
import whisp.chat.core.FriendsListener
import whisp.chat.core.GroupDetails
import whisp.chat.core.GroupHistoryEntry
import whisp.chat.core.GroupInboxListener
import whisp.chat.core.GroupSendRequest
import whisp.chat.core.GroupSummary
import whisp.chat.core.GroupsListener
import whisp.chat.core.HistoryFilter
import whisp.chat.core.InboxCounts
import whisp.chat.core.InboxCountsListener
import whisp.chat.core.InboxItem
import whisp.chat.core.InboxListener
import whisp.chat.core.NoHandle
import whisp.chat.core.NotificationPreferences
import whisp.chat.core.NotificationTarget
import whisp.chat.core.OpenedWhisp
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxListener
import whisp.chat.core.ProfileRefresh
import whisp.chat.core.PushRegistration
import whisp.chat.core.RegisteredDevice
import whisp.chat.core.ReplayableFriend
import whisp.chat.core.ReplaysListener
import whisp.chat.core.ReportRequest
import whisp.chat.core.SafetyStatus
import whisp.chat.core.SendInterruption
import whisp.chat.core.SendRequest
import whisp.chat.core.SendStep
import whisp.chat.core.SentWhisp
import whisp.chat.core.SessionListener
import whisp.chat.core.SessionState
import whisp.chat.core.SignInRequest
import whisp.chat.core.Subscription
import whisp.chat.core.TransferOutcome
import whisp.chat.core.UserSearchResult
import whisp.chat.core.WhispCoreInterface

/**
 * In-memory [WhispCoreInterface]. Every call fails with `NotImplemented` unless a
 * test overrides the matching handler. Listeners are kept so tests can publish
 * snapshots. Never loads the native library: [Subscription] uses UniFFI's
 * `NoHandle` fake constructor.
 */
open class FakeCore : WhispCoreInterface {
    var session: SessionState = SessionState.SignedOut
    val calls = mutableListOf<String>()

    var onBeginSignIn: suspend (AuthProvider) -> SignInRequest = { notImplemented("begin_sign_in") }
    var onCompleteSignIn: suspend (String) -> Account = { notImplemented("complete_sign_in") }
    var onDevSession: suspend (String) -> Account = { notImplemented("sign_in_with_dev_session") }
    var onFriends: suspend () -> List<Friend> = { notImplemented("friends") }
    var onSearchUsers: suspend (String) -> List<UserSearchResult> = { notImplemented("search_users") }
    var onFriendRequests: suspend () -> List<FriendRequest> = { notImplemented("friend_requests") }
    var onSendFriendRequest: suspend (String) -> Unit = { notImplemented("send_friend_request") }
    var onAcceptFriendRequest: suspend (String) -> Unit = { notImplemented("accept_friend_request") }
    var onRemoveFriend: suspend (String) -> Unit = { notImplemented("remove_friend") }
    var onGroups: suspend () -> List<GroupSummary> = { notImplemented("groups") }
    var onGroup: suspend (String) -> GroupDetails = { notImplemented("group") }
    var onCreateGroup: suspend (String, List<String>) -> String = { _, _ -> notImplemented("create_group") }
    var onAddGroupMembers: suspend (String, List<String>) -> Unit = { _, _ -> notImplemented("add_group_members") }
    var onRenameGroup: suspend (String, String) -> Unit = { _, _ -> notImplemented("rename_group") }
    var onGroupInbox: suspend (String) -> List<InboxItem> = { notImplemented("group_inbox") }
    var onGroupHistory: suspend (String) -> List<GroupHistoryEntry> = { emptyList() }
    var onConversationEncryption: suspend (ConversationTarget) -> ConversationEncryption = { notImplemented("conversation_encryption") }
    var onEnqueueSend: suspend (SendRequest) -> String = { notImplemented("enqueue_send") }
    var onEnqueueGroupSend: suspend (GroupSendRequest) -> String = { notImplemented("enqueue_group_send") }
    var onSafetyStatus: suspend () -> SafetyStatus = { notImplemented("safety_status") }
    var onAcceptContentPolicy: suspend () -> Unit = { notImplemented("accept_content_policy") }
    var onBlockedUsers: suspend () -> List<BlockedUser> = { notImplemented("blocked_users") }
    var onBlockUser: suspend (String) -> Unit = { notImplemented("block_user") }
    var onUnblockUser: suspend (String) -> Unit = { notImplemented("unblock_user") }
    var onReportUser: suspend (ReportRequest) -> Unit = { notImplemented("report_user") }
    var onRefreshInbox: suspend () -> List<InboxItem> = { notImplemented("refresh_inbox") }
    var onOutbox: suspend () -> List<OutboxItem> = { notImplemented("outbox") }
    var onOpenWhisp: suspend (String) -> OpenedWhisp = { notImplemented("open_whisp") }
    var onOpenReplay: suspend (String) -> List<OpenedWhisp> = { notImplemented("open_replay") }
    var onArmReplay: (String) -> Boolean = { true }
    var onAcknowledge: suspend (String) -> Unit = { notImplemented("acknowledge_viewed") }
    var onRelease: suspend (String) -> Unit = { notImplemented("release_whisp") }
    var onConfirmUnviewed: suspend (String) -> Unit = {}
    var onDevices: suspend () -> List<RegisteredDevice> = { notImplemented("devices") }
    var onRevokeDevice: suspend (String) -> Unit = { notImplemented("revoke_device") }
    var onResetPreview: suspend () -> EncryptionResetPreview = { notImplemented("encryption_reset_preview") }
    var onResetEncryption: suspend (String?) -> DeviceInfo = { notImplemented("reset_encryption") }
    var onDeleteAccount: suspend () -> Unit = { notImplemented("delete_account") }
    var onDiscordProfile: suspend (String) -> DiscordProfile = { notImplemented("discord_profile") }
    var onRefreshDiscordProfile: suspend (String, ProfileRefresh) -> DiscordProfile = { _, _ ->
        notImplemented("refresh_discord_profile")
    }
    var onNotificationPreferences: suspend () -> NotificationPreferences = { notImplemented("notification_preferences") }
    var onSetNotificationPreferences: suspend (NotificationPreferences) -> Unit = {
        notImplemented("set_notification_preferences")
    }
    var onRegisterPushToken: suspend (PushRegistration) -> String = { notImplemented("register_push_token") }
    var onRefreshForNotification: suspend (NotificationTarget) -> Unit = { notImplemented("refresh_for_notification") }
    var onPrepareDevice: suspend () -> DeviceInfo = { notImplemented("prepare_device") }
    var onReshareSentKeys: suspend () -> UInt = { notImplemented("reshare_sent_keys") }
    var onCheckAppVersion: suspend () -> AppUpdatePolicy = { AppUpdatePolicy.Supported }
    var counts = InboxCounts(0u, 0u, 0u)
    var steps: ArrayDeque<() -> SendStep> = ArrayDeque()
    var onReportInterruption: suspend (String, SendInterruption) -> SendStep = { _, _ ->
        SendStep.Blocked("paused")
    }
    val transferResults = mutableListOf<Pair<String, TransferOutcome>>()
    var onPurgePlaintext: () -> Unit = {}

    val inboxListeners = mutableListOf<InboxListener>()
    val outboxListeners = mutableListOf<OutboxListener>()
    val friendsListeners = mutableListOf<FriendsListener>()
    val requestListeners = mutableListOf<FriendRequestsListener>()
    val groupsListeners = mutableListOf<GroupsListener>()
    val groupInboxListeners = mutableMapOf<String, MutableList<GroupInboxListener>>()
    val replayListeners = mutableListOf<ReplaysListener>()
    var replayable: List<ReplayableFriend> = emptyList()
    val sessionListeners = mutableListOf<SessionListener>()

    /** Becomes [session] and tells every session listener, as the core does on a change. */
    fun publishSession(state: SessionState) {
        session = state
        sessionListeners.forEach { it.onSessionChanged(state) }
    }

    fun publishFriends(friends: List<Friend>) = friendsListeners.forEach { it.onFriendsChanged(friends) }

    fun publishInbox(items: List<InboxItem>) = inboxListeners.forEach { it.onInboxChanged(items) }

    fun publishOutbox(items: List<OutboxItem>) = outboxListeners.forEach { it.onOutboxChanged(items) }

    fun publishRequests(requests: List<FriendRequest>) = requestListeners.forEach { it.onFriendRequestsChanged(requests) }

    fun publishGroups(groups: List<GroupSummary>) = groupsListeners.forEach { it.onGroupsChanged(groups) }

    fun publishReplays(items: List<ReplayableFriend>) {
        replayable = items
        replayListeners.forEach { it.onReplaysChanged(items) }
    }

    private fun notImplemented(operation: String): Nothing = throw CoreException.NotImplemented(operation)

    private fun subscription() = Subscription(NoHandle)

    // Session and account

    override fun sessionState(): SessionState = session

    override fun subscribeSession(listener: SessionListener): Subscription {
        sessionListeners += listener
        listener.onSessionChanged(session)
        return subscription()
    }

    override suspend fun restoreSession(): SessionState {
        calls += "restoreSession"
        return session
    }

    override suspend fun beginSignIn(provider: AuthProvider): SignInRequest = onBeginSignIn(provider)

    override suspend fun completeSignIn(callbackUrl: String): Account {
        calls += "completeSignIn:$callbackUrl"
        return onCompleteSignIn(callbackUrl)
    }

    override suspend fun signInWithDevSession(sessionToken: String): Account {
        calls += "signInWithDevSession:$sessionToken"
        return onDevSession(sessionToken)
    }

    override suspend fun currentAccount(): Account = notImplemented("current_account")

    override suspend fun signOut() {
        calls += "signOut"
        session = SessionState.SignedOut
    }

    override suspend fun deleteAccount() {
        calls += "deleteAccount"
        onDeleteAccount()
    }

    override suspend fun discordProfile(userId: String): DiscordProfile = onDiscordProfile(userId)

    override suspend fun refreshDiscordProfile(userId: String, mode: ProfileRefresh): DiscordProfile {
        calls += "refreshDiscordProfile:$userId:$mode"
        return onRefreshDiscordProfile(userId, mode)
    }

    // Devices

    override suspend fun prepareDevice(): DeviceInfo = onPrepareDevice()

    override suspend fun reshareSentKeys(): UInt = onReshareSentKeys()

    override suspend fun checkAppVersion(): AppUpdatePolicy {
        calls += "checkAppVersion"
        return onCheckAppVersion()
    }

    override suspend fun devices(): List<RegisteredDevice> = onDevices()

    override suspend fun revokeDevice(deviceId: String) {
        calls += "revokeDevice:$deviceId"
        onRevokeDevice(deviceId)
    }

    override suspend fun encryptionResetPreview(): EncryptionResetPreview = onResetPreview()

    override suspend fun resetEncryption(confirmedDeviceId: String?): DeviceInfo {
        calls += "resetEncryption:$confirmedDeviceId"
        return onResetEncryption(confirmedDeviceId)
    }

    // Friends

    override fun cachedFriendHistory(friendId: String): FriendHistoryPage? = null

    override suspend fun refreshFriendHistory(friendId: String, filter: HistoryFilter, previous: FriendHistoryPage) = previous

    override suspend fun historyMedia(friendId: String, page: FriendHistoryPage) = page

    override suspend fun friendHistory(friendId: String, filter: HistoryFilter, cursor: String?): FriendHistoryPage =
        error("unexpected friendHistory")

    override suspend fun friends(): List<Friend> = onFriends()

    override fun subscribeFriends(listener: FriendsListener): Subscription {
        friendsListeners += listener
        return subscription()
    }

    override suspend fun searchUsers(query: String): List<UserSearchResult> {
        calls += "searchUsers:$query"
        return onSearchUsers(query)
    }

    override suspend fun friendRequests(): List<FriendRequest> = onFriendRequests()

    override fun subscribeFriendRequests(listener: FriendRequestsListener): Subscription {
        requestListeners += listener
        return subscription()
    }

    override suspend fun sendFriendRequest(userId: String) {
        calls += "sendFriendRequest:$userId"
        onSendFriendRequest(userId)
    }

    override suspend fun acceptFriendRequest(requestId: String) {
        calls += "acceptFriendRequest:$requestId"
        onAcceptFriendRequest(requestId)
    }

    override suspend fun declineFriendRequest(requestId: String) {
        calls += "declineFriendRequest:$requestId"
        notImplemented("decline_friend_request")
    }

    override suspend fun removeFriend(friendId: String) {
        calls += "removeFriend:$friendId"
        onRemoveFriend(friendId)
    }

    // Groups

    override suspend fun groups(): List<GroupSummary> = onGroups()

    override fun subscribeGroups(listener: GroupsListener): Subscription {
        groupsListeners += listener
        return subscription()
    }

    override suspend fun group(groupId: String): GroupDetails = onGroup(groupId)

    override suspend fun createGroup(name: String, memberIds: List<String>): String {
        calls += "createGroup:$name:${memberIds.joinToString(",")}"
        return onCreateGroup(name, memberIds)
    }

    override suspend fun addGroupMembers(groupId: String, userIds: List<String>) {
        calls += "addGroupMembers:$groupId:${userIds.joinToString(",")}"
        onAddGroupMembers(groupId, userIds)
    }

    override suspend fun renameGroup(groupId: String, name: String) {
        calls += "renameGroup:$groupId:$name"
        onRenameGroup(groupId, name)
    }

    override suspend fun leaveGroup(groupId: String) {
        calls += "leaveGroup:$groupId"
        notImplemented("leave_group")
    }

    /** Publishes what it loaded before returning it, as the core does. */
    override suspend fun groupInbox(groupId: String): List<InboxItem> =
        onGroupInbox(groupId).also { items -> groupInboxListeners[groupId].orEmpty().forEach { it.onGroupInboxChanged(items) } }

    override suspend fun groupHistory(groupId: String): List<GroupHistoryEntry> = onGroupHistory(groupId)

    override fun subscribeGroupInbox(groupId: String, listener: GroupInboxListener): Subscription {
        groupInboxListeners.getOrPut(groupId) { mutableListOf() } += listener
        return subscription()
    }

    override suspend fun conversationEncryption(target: ConversationTarget): ConversationEncryption =
        onConversationEncryption(target)

    override suspend fun enqueueGroupSend(request: GroupSendRequest): String = onEnqueueGroupSend(request)

    // Safety

    override suspend fun safetyStatus(): SafetyStatus {
        calls += "safetyStatus"
        return onSafetyStatus()
    }

    override suspend fun acceptContentPolicy() {
        calls += "acceptContentPolicy"
        onAcceptContentPolicy()
    }

    override suspend fun blockedUsers(): List<BlockedUser> = onBlockedUsers()

    override suspend fun blockUser(userId: String) {
        calls += "blockUser:$userId"
        onBlockUser(userId)
    }

    override suspend fun unblockUser(userId: String) {
        calls += "unblockUser:$userId"
        onUnblockUser(userId)
    }

    override suspend fun reportUser(report: ReportRequest) {
        calls += "reportUser:${report.userId}:${report.reason}"
        onReportUser(report)
    }

    // Push

    override suspend fun registerPushToken(registration: PushRegistration): String = onRegisterPushToken(registration)

    override suspend fun unregisterPushToken(expoPushToken: String) {
        calls += "unregisterPushToken:$expoPushToken"
    }

    override suspend fun notificationPreferences(): NotificationPreferences = onNotificationPreferences()

    override suspend fun setNotificationPreferences(preferences: NotificationPreferences) {
        calls += "setNotificationPreferences:${preferences.messages}:${preferences.friendActivity}"
        onSetNotificationPreferences(preferences)
    }

    override suspend fun refreshForNotification(target: NotificationTarget) {
        calls += "refreshForNotification"
        onRefreshForNotification(target)
    }

    // Counts and history

    override fun inboxCounts(): InboxCounts = counts

    override fun subscribeInboxCounts(listener: InboxCountsListener): Subscription {
        listener.onInboxCountsChanged(counts)
        return subscription()
    }

    override fun replayableFriends(): List<ReplayableFriend> = replayable

    override fun subscribeReplays(listener: ReplaysListener): Subscription {
        replayListeners += listener
        listener.onReplaysChanged(replayable)
        return subscription()
    }

    override fun armReplay(senderId: String): Boolean {
        calls += "armReplay:$senderId"
        return onArmReplay(senderId)
    }

    override suspend fun openReplay(senderId: String): List<OpenedWhisp> {
        calls += "openReplay:$senderId"
        return onOpenReplay(senderId)
    }

    override suspend fun sentWhisps(): List<SentWhisp> = notImplemented("sent_whisps")

    // Sending

    override suspend fun enqueueSend(request: SendRequest): String = onEnqueueSend(request)

    override suspend fun outbox(): List<OutboxItem> = onOutbox()

    override fun subscribeOutbox(listener: OutboxListener): Subscription {
        outboxListeners += listener
        return subscription()
    }

    override suspend fun retrySend(jobId: String) {
        calls += "retrySend:$jobId"
    }

    override suspend fun dismissSend(jobId: String) {
        calls += "dismissSend:$jobId"
    }

    override suspend fun advanceSend(jobId: String): SendStep {
        calls += "advanceSend"
        val next = steps.removeFirstOrNull() ?: error("advanceSend called more often than scripted")
        return next()
    }

    override suspend fun reportSendInterruption(jobId: String, reason: SendInterruption): SendStep {
        calls += "reportSendInterruption:$reason"
        return onReportInterruption(jobId, reason)
    }

    override fun recordTransferResult(transferTag: String, outcome: TransferOutcome) {
        transferResults += transferTag to outcome
    }

    // Receiving

    override suspend fun refreshInbox(): List<InboxItem> = onRefreshInbox()

    var onStartLiveUpdates: suspend () -> Subscription = { subscription() }

    override suspend fun startLiveUpdates(): Subscription = onStartLiveUpdates()

    override fun subscribeInbox(listener: InboxListener): Subscription {
        inboxListeners += listener
        return subscription()
    }

    override suspend fun openWhisp(deliveryId: String): OpenedWhisp {
        calls += "openWhisp:$deliveryId"
        return onOpenWhisp(deliveryId)
    }

    override suspend fun acknowledgeViewed(deliveryId: String) {
        calls += "acknowledgeViewed:$deliveryId"
        onAcknowledge(deliveryId)
    }

    override suspend fun releaseWhisp(deliveryId: String) {
        calls += "releaseWhisp:$deliveryId"
        onRelease(deliveryId)
    }

    override suspend fun confirmUnviewed(deliveryId: String) {
        calls += "confirmUnviewed:$deliveryId"
        onConfirmUnviewed(deliveryId)
    }

    override fun purgePlaintext() {
        calls += "purgePlaintext"
        onPurgePlaintext()
    }
}
