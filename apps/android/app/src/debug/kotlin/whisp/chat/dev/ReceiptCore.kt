package whisp.chat.dev

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import whisp.chat.core.*
import java.io.File
import java.io.IOException
import java.time.Instant

/** In-memory, process-scoped backend. All app routes use this same inbox and cannot reach a real account. */
internal class ReceiptCore(private val context: Context, private val scope: CoroutineScope) : WhispCoreInterface {
    private val account = Account("sample", "Rae (demo)", "file:///android_asset/parrot.jpg", "rae")
    private val session = MutableStateFlow<SessionState>(SessionState.SignedIn(account))
    private val rows = MutableStateFlow(samples(Instant.now()))

    private fun <T> MutableStateFlow<T>.listen(receive: (T) -> Unit): Subscription {
        val job = scope.launch { collect { receive(it) } }
        return object : Subscription(NoHandle) {
            override fun close() = job.cancel()
        }
    }

    override fun sessionState() = session.value
    override fun subscribeSession(listener: SessionListener) = session.listen(listener::onSessionChanged)
    override suspend fun restoreSession() = session.value
    override suspend fun currentAccount() = account
    override suspend fun signOut() { session.value = SessionState.SignedOut }
    override suspend fun startLiveUpdates() = Subscription(NoHandle)
    override suspend fun prepareDevice() = DeviceInfo("preview")
    override suspend fun reshareSentKeys() = 0u
    override suspend fun checkAppVersion() = AppUpdatePolicy.Supported
    override suspend fun safetyStatus() = SafetyStatus.Allowed
    override suspend fun conversationEncryption(target: ConversationTarget) = ConversationEncryption.NotEstablished

    override suspend fun discordProfile(userId: String): DiscordProfile {
        if (userId == account.id) return DiscordProfile(account.name, account.discordUsername, account.imageUrl, null, false)
        val friend = sample(userId).friend
        return DiscordProfile(friend.name, null, friend.imageUrl, null, false)
    }

    override suspend fun refreshDiscordProfile(userId: String, mode: ProfileRefresh) = discordProfile(userId)

    private fun sample(id: String) = rows.value.firstOrNull { it.friend.id == id } ?: throw CoreException.NotFound("friend")
    private fun counts(list: List<Sample>) = InboxCounts(list.sumOf { it.friend.unreadCount }, 0u, 0u)
    override fun inboxCounts() = counts(rows.value)
    override fun subscribeInboxCounts(listener: InboxCountsListener) = rows.listen { listener.onInboxCountsChanged(counts(it)) }
    override fun subscribeInbox(listener: InboxListener) = rows.listen { listener.onInboxChanged(it.flatMap(Sample::inbox)) }
    override fun subscribeFriends(listener: FriendsListener) = rows.listen { listener.onFriendsChanged(it.map(Sample::friend)) }
    override fun replayableFriends() = emptyList<ReplayableFriend>()
    override fun subscribeReplays(listener: ReplaysListener) = Subscription(NoHandle).also { listener.onReplaysChanged(emptyList()) }
    override fun armReplay(senderId: String) = false
    override suspend fun openReplay(senderId: String): List<OpenedWhisp> = unavailable("openReplay")
    override suspend fun friends() = rows.value.map(Sample::friend)
    override suspend fun refreshInbox() = rows.value.flatMap(Sample::inbox)
    override fun cachedFriendHistory(friendId: String) = sample(friendId).history
    override suspend fun historyMedia(friendId: String, page: FriendHistoryPage) = page
    override suspend fun refreshFriendHistory(friendId: String, filter: HistoryFilter, previous: FriendHistoryPage) =
        friendHistory(friendId, filter, null)

    override suspend fun friendHistory(friendId: String, filter: HistoryFilter, cursor: String?): FriendHistoryPage {
        val history = sample(friendId).history
        if (filter == HistoryFilter.ALL) return history
        return history.copy(entries = history.entries.filter { it.sentByMe == (filter == HistoryFilter.SENT) })
    }

    override suspend fun openWhisp(deliveryId: String): OpenedWhisp {
        val item = refreshInbox().firstOrNull { it.deliveryId == deliveryId } ?: throw CoreException.NotFound("delivery")
        val kind = checkNotNull(item.mediaKind)
        val asset = when (kind) {
            MediaKind.PHOTO -> if (deliveryId.endsWith("-previous")) "parrot.jpg" else "eagle.jpg"
            MediaKind.VIDEO -> "sunset.mp4"
        }
        val file = withContext(Dispatchers.IO) {
            try {
                val target = File(context.cacheDir, "sample-$asset")
                if (!target.isFile) {
                    context.assets.open(asset).use { input -> target.outputStream().use { input.copyTo(it) } }
                }
                target
            } catch (e: IOException) {
                throw CoreException.Storage("load sample", e.message ?: asset)
            }
        }
        return OpenedWhisp(deliveryId, item.messageId, item.senderId, kind, file.path)
    }

    override suspend fun acknowledgeViewed(deliveryId: String) {
        rows.update { list -> list.map { it.viewed(deliveryId) } }
    }

    override suspend fun confirmUnviewed(deliveryId: String) = Unit
    override suspend fun releaseWhisp(deliveryId: String) = Unit
    override fun purgePlaintext() = Unit
    override suspend fun groups() = emptyList<GroupSummary>()
    override suspend fun friendRequests() = emptyList<FriendRequest>()
    override suspend fun outbox() = emptyList<OutboxItem>()
    override suspend fun sentWhisps() = emptyList<SentWhisp>()
    override suspend fun blockedUsers() = emptyList<BlockedUser>()
    override suspend fun devices() = emptyList<RegisteredDevice>()
    override suspend fun searchUsers(query: String) = emptyList<UserSearchResult>()
    override suspend fun notificationPreferences() = NotificationPreferences(false, false)
    override fun subscribeGroups(listener: GroupsListener) = Subscription(NoHandle).also { listener.onGroupsChanged(emptyList()) }
    override fun subscribeOutbox(listener: OutboxListener) = Subscription(NoHandle).also { listener.onOutboxChanged(emptyList()) }
    override fun subscribeFriendRequests(listener: FriendRequestsListener) =
        Subscription(NoHandle).also { listener.onFriendRequestsChanged(emptyList()) }

    // Accept the local export for camera demos. No journal, upload or delivery.
    override suspend fun enqueueSend(request: SendRequest): String = "sample-${java.util.UUID.randomUUID()}"

    // Unsupported operations never fall through to the real backend.
    private fun unavailable(operation: String): Nothing = throw CoreException.NotImplemented(operation)
    override suspend fun deleteAccount(): Unit = unavailable("deleteAccount")
    override suspend fun encryptionResetPreview(): EncryptionResetPreview = unavailable("encryptionResetPreview")
    override suspend fun resetEncryption(confirmedDeviceId: String?): DeviceInfo = unavailable("resetEncryption")
    override suspend fun revokeDevice(deviceId: String): Unit = unavailable("revokeDevice")
    override suspend fun advanceSend(jobId: String): SendStep = unavailable("advanceSend")
    override suspend fun beginSignIn(provider: AuthProvider): SignInRequest = unavailable("beginSignIn")
    override suspend fun completeSignIn(callbackUrl: String): Account = unavailable("completeSignIn")
    override suspend fun dismissSend(jobId: String): Unit = unavailable("dismissSend")
    override fun recordTransferResult(transferTag: String, outcome: TransferOutcome): Unit = unavailable("recordTransferResult")
    override suspend fun reportSendInterruption(jobId: String, reason: SendInterruption): SendStep = unavailable("reportSendInterruption")
    override suspend fun retrySend(jobId: String): Unit = unavailable("retrySend")
    override suspend fun signInWithDevSession(sessionToken: String): Account = unavailable("signInWithDevSession")
    override suspend fun acceptFriendRequest(requestId: String): Unit = unavailable("acceptFriendRequest")
    override suspend fun declineFriendRequest(requestId: String): Unit = unavailable("declineFriendRequest")
    override suspend fun removeFriend(friendId: String): Unit = unavailable("removeFriend")
    override suspend fun sendFriendRequest(userId: String): Unit = unavailable("sendFriendRequest")
    override suspend fun addGroupMembers(groupId: String, userIds: List<String>): Unit = unavailable("addGroupMembers")
    override suspend fun createGroup(name: String, memberIds: List<String>): String = unavailable("createGroup")
    override suspend fun enqueueGroupSend(request: GroupSendRequest): String = unavailable("enqueueGroupSend")
    override suspend fun group(groupId: String): GroupDetails = unavailable("group")
    override suspend fun groupHistory(groupId: String): List<GroupHistoryEntry> = unavailable("groupHistory")
    override suspend fun groupInbox(groupId: String): List<InboxItem> = unavailable("groupInbox")
    override suspend fun leaveGroup(groupId: String): Unit = unavailable("leaveGroup")
    override suspend fun renameGroup(groupId: String, name: String): Unit = unavailable("renameGroup")
    override fun subscribeGroupInbox(groupId: String, listener: GroupInboxListener): Subscription = unavailable("subscribeGroupInbox")
    override suspend fun refreshForNotification(target: NotificationTarget): Unit = unavailable("refreshForNotification")
    override suspend fun registerPushToken(registration: PushRegistration): String = unavailable("registerPushToken")
    override suspend fun setNotificationPreferences(preferences: NotificationPreferences): Unit = unavailable("setNotificationPreferences")
    override suspend fun unregisterPushToken(expoPushToken: String): Unit = unavailable("unregisterPushToken")
    override suspend fun acceptContentPolicy(): Unit = unavailable("acceptContentPolicy")
    override suspend fun blockUser(userId: String): Unit = unavailable("blockUser")
    override suspend fun reportUser(report: ReportRequest): Unit = unavailable("reportUser")
    override suspend fun unblockUser(userId: String): Unit = unavailable("unblockUser")
}

private data class Sample(val friend: Friend, val history: FriendHistoryPage) {
    val inbox = history.entries.filter { it.unread }.map {
        InboxItem(it.id, it.id, friend.id, friend.name, it.sentAt, it.mediaKind)
    }

    fun viewed(id: String): Sample {
        if (inbox.none { it.deliveryId == id }) return this
        val entries = history.entries.map {
            if (it.id == id && it.unread) it.copy(openedAt = Instant.now()) else it
        }
        val latest = entries.firstOrNull { it.unread } ?: entries.first()
        return Sample(
            friend.copy(
                unreadCount = entries.count { it.unread }.toUInt(),
                activity = FriendActivity.Received(latest.mediaKind, latest.sentAt, latest.unread, replayed = false),
            ),
            history.copy(entries = entries),
        )
    }
}

private val FriendHistoryEntry.unread get() = !sentByMe && openedAt == null

private fun samples(now: Instant): List<Sample> {
    fun row(name: String, avatar: String, streak: UInt, minutes: Long, kind: MediaKind, sent: Boolean, opened: Boolean, earlierPhoto: Boolean = false): Sample {
        val at = now.minusSeconds(minutes * 60)
        val activity = if (sent) FriendActivity.Sent(kind, at, opened, replayed = false) else FriendActivity.Received(kind, at, !opened, replayed = false)
        val entries = listOf(
            FriendHistoryEntry("$avatar-latest", sent, at, if (opened) at.plusSeconds(20) else null, mediaKind = kind),
            FriendHistoryEntry("$avatar-previous", false, at.minusSeconds(600), if (earlierPhoto) null else at.minusSeconds(540), mediaKind = MediaKind.PHOTO),
            FriendHistoryEntry("$avatar-video", true, at.minusSeconds(900), null, mediaKind = MediaKind.VIDEO),
            FriendHistoryEntry("$avatar-photo", true, at.minusSeconds(1200), at.minusSeconds(1100), mediaKind = MediaKind.PHOTO),
            FriendHistoryEntry("$avatar-first", false, at.minusSeconds(3600), at.minusSeconds(3000), mediaKind = MediaKind.VIDEO),
        )
        val unread = entries.count { it.unread }.toUInt()
        val friend = Friend(avatar, name, "file:///android_asset/$avatar.jpg", streak, unreadCount = unread, activity = activity)
        val outgoing = entries.count { it.sentByMe }
        return Sample(friend, FriendHistoryPage(outgoing.toUInt(), (entries.size - outgoing).toUInt(), entries, null))
    }
    return listOf(
        row("Maya Chen", "lotus", 12u, 2, MediaKind.PHOTO, sent = false, opened = false, earlierPhoto = true),
        row("Priya Natarajan", "sunflower", 0u, 9, MediaKind.VIDEO, sent = false, opened = false),
        row("Eli Novak", "zebra", 0u, 14, MediaKind.VIDEO, sent = false, opened = false, earlierPhoto = true),
        row("Sam Okafor", "snowflake", 0u, 18, MediaKind.PHOTO, sent = true, opened = false),
        row("Theo Park", "owl", 4u, 27, MediaKind.VIDEO, sent = true, opened = false),
        row("Ava Thompson", "earth", 3u, 40, MediaKind.PHOTO, sent = true, opened = true),
        row("Jordan Lee", "guitar", 0u, 60, MediaKind.VIDEO, sent = true, opened = true),
        row("Noah Kim", "leaf", 0u, 120, MediaKind.PHOTO, sent = false, opened = true),
        row("Omar Haddad", "penguin", 9u, 180, MediaKind.VIDEO, sent = false, opened = true),
    )
}
