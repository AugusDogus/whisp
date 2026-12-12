package whisp.chat.feature.friends

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import whisp.chat.core.ConversationEncryption
import whisp.chat.core.ConversationTarget
import whisp.chat.core.Friend
import whisp.chat.core.FriendActivity
import whisp.chat.core.GroupSummary
import whisp.chat.core.InboxItem
import whisp.chat.core.MediaKind
import java.time.Instant
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxStatus
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.data.UiError
import whisp.chat.data.friendRequestSnapshots
import whisp.chat.data.friendSnapshots
import whisp.chat.data.groupSnapshots
import whisp.chat.data.inboxSnapshots
import whisp.chat.data.outboxSnapshots
import whisp.chat.feature.send.SendScheduling
import whisp.chat.feature.send.SendStart

/** A reload of the list in flight, and who asked for it. */
enum class Refresh {
    None,

    /** Opening or coming back to Friends: the lists update in place. */
    Quiet,

    /** Pull to refresh: the spinner shows until it finishes. */
    Pulled,
}

data class FriendsUiState(
    val friends: List<Friend> = emptyList(),
    val groups: List<GroupSummary> = emptyList(),
    val inbox: List<InboxItem> = emptyList(),
    val outbox: List<OutboxItem> = emptyList(),
    val requestCount: Int = 0,
    val query: String = "",
    /** True until the first refresh finishes. */
    val loading: Boolean = true,
    val refresh: Refresh = Refresh.None,
    /** Why the last refresh failed; lists keep their last values. */
    val error: UiError? = null,
) {
    private val needle get() = query.trim()

    /** Only a pull shows the pull-to-refresh spinner, and not over the first load. */
    val showsPullSpinner: Boolean get() = refresh == Refresh.Pulled && !loading

    /** Matching friends in [FriendOrder.list]: waiting whisps first. */
    val visibleFriends: List<Friend>
        get() = (if (needle.isEmpty()) friends else friends.filter { it.name.contains(needle, ignoreCase = true) })
            .sortedWith(FriendOrder.list)

    val visibleGroups: List<GroupSummary>
        get() = if (needle.isEmpty()) groups else groups.filter { it.name.contains(needle, ignoreCase = true) }

    /** Sends that stopped and need the user: retry or dismiss. */
    val needsAttention: List<OutboxItem>
        get() = outbox.filter { it.status is OutboxStatus.Blocked || it.status is OutboxStatus.Failed }

    val unreadCount: Int get() = inbox.size

    /**
     * Every unopened whisp on the rail, direct and group: the header line and the
     * hearth's warmth. Summed from the rail so the header never disagrees with it.
     */
    val totalUnread: Int
        get() = allWaiting.sumOf { it.count }

    /**
     * The New rail: friends, groups and strangers with unopened whisps, newest
     * first. Hidden while searching.
     */
    val newRail: List<RailItem>
        get() = if (needle.isNotEmpty()) emptyList() else allWaiting

    private val allWaiting: List<RailItem>
        get() {
            val direct = inbox.filter { it.groupId == null }
            val friendIds = friends.map { it.id }.toSet()
            val fromFriends = friends.filter { it.unreadCount > 0u }.map { friend ->
                val items = direct.filter { it.senderId == friend.id }
                val newest = items.maxByOrNull { it.receivedAt }
                RailItem.FromFriend(
                    friend,
                    friend.unreadCount.toInt(),
                    newest?.mediaKind ?: (friend.activity as? FriendActivity.Received)?.mediaKind,
                    newest?.receivedAt ?: (friend.activity as? FriendActivity.Received)?.at,
                )
            }
            val fromStrangers = direct.filter { it.senderId !in friendIds }.groupBy { it.senderId }.map { (id, items) ->
                val newest = items.maxBy { it.receivedAt }
                RailItem.FromStranger(id, items.firstNotNullOfOrNull { it.senderName }, items.size, newest.mediaKind, newest.receivedAt)
            }
            val fromGroups = groups.filter { it.unreadCount > 0u }.map { RailItem.FromGroup(it, it.lastMessageAt) }
            return (fromFriends + fromStrangers + fromGroups).sortedByDescending { it.at ?: Instant.MIN }
        }

    /** [friendId]'s unread direct whisps, oldest first (viewing order). */
    fun unreadFrom(friendId: String): List<InboxItem> =
        inbox.filter { it.senderId == friendId }.sortedBy { it.receivedAt }

    fun nameOf(userId: String): String? = friends.firstOrNull { it.id == userId }?.name
}

/** Someone (or a group) in the New rail, with when their newest whisp arrived. */
sealed interface RailItem {
    /** Stable list key, also the shared-avatar source ("rail-<id>"). */
    val key: String
    val at: Instant?

    /** Unopened whisps waiting from them. */
    val count: Int

    data class FromFriend(val friend: Friend, override val count: Int, val kind: MediaKind?, override val at: Instant?) : RailItem {
        override val key get() = "rail-${friend.id}"
    }

    /** Someone who is not your friend (yet) sent you a whisp. */
    data class FromStranger(
        val senderId: String,
        val name: String?,
        override val count: Int,
        val kind: MediaKind?,
        override val at: Instant,
    ) : RailItem {
        override val key get() = "rail-$senderId"
    }

    data class FromGroup(val group: GroupSummary, override val at: Instant?) : RailItem {
        override val key get() = "rail-group-${group.id}"
        override val count get() = group.unreadCount.toInt()
    }
}

/** One-shot results shown in a snackbar. */
sealed interface FriendsMessage {
    data class Removed(val name: String) : FriendsMessage

    data class LeftGroup(val name: String) : FriendsMessage

    data class Failed(val error: UiError) : FriendsMessage
}

class FriendsViewModel(
    private val core: WhispCoreInterface,
    private val sends: SendScheduling,
) : ViewModel() {
    private val _state = MutableStateFlow(FriendsUiState())
    val state: StateFlow<FriendsUiState> = _state.asStateFlow()

    private val _messages = Channel<FriendsMessage>(Channel.BUFFERED)
    val messages: Flow<FriendsMessage> = _messages.receiveAsFlow()

    init {
        viewModelScope.launch { core.friendSnapshots().collect { rows -> _state.update { it.copy(friends = rows) } } }
        viewModelScope.launch { core.groupSnapshots().collect { groups -> _state.update { it.copy(groups = groups) } } }
        viewModelScope.launch { core.inboxSnapshots().collect { items -> _state.update { it.copy(inbox = items) } } }
        viewModelScope.launch { core.outboxSnapshots().collect { items -> _state.update { it.copy(outbox = items) } } }
        viewModelScope.launch {
            core.friendRequestSnapshots().collect { requests -> _state.update { it.copy(requestCount = requests.size) } }
        }
        refresh()
    }

    fun setQuery(query: String) = _state.update { it.copy(query = query) }

    /** Reloads everything the list shows, in place; each listener republishes on success. */
    fun refresh() {
        if (_state.value.refresh != Refresh.None) return
        _state.update { it.copy(refresh = Refresh.Quiet) }
        reload()
    }

    /** Pull to refresh: reloads with the spinner, or shows it over a reload already running. */
    fun pullToRefresh() {
        val running = _state.value.refresh != Refresh.None
        _state.update { it.copy(refresh = Refresh.Pulled) }
        if (!running) reload()
    }

    private fun reload() {
        viewModelScope.launch {
            // refreshInbox also republishes friend rows (sender names and activity).
            val inbox = async { CoreOutcome.of { core.refreshInbox() } }
            val groups = async { CoreOutcome.of { core.groups() } }
            val requests = async { CoreOutcome.of { core.friendRequests() } }
            val outbox = async { CoreOutcome.of { core.outbox() } }
            val results = listOf(inbox.await(), groups.await(), requests.await(), outbox.await())
            _state.update { current ->
                current.copy(
                    loading = false,
                    refresh = Refresh.None,
                    error = results.filterIsInstance<CoreOutcome.Failure>().firstOrNull()?.error,
                )
            }
        }
    }

    fun removeFriend(friend: Friend) = act(onSuccess = FriendsMessage.Removed(friend.name)) {
        core.removeFriend(friend.id)
    }

    fun leaveGroup(group: GroupSummary) = act(onSuccess = FriendsMessage.LeftGroup(group.name)) {
        core.leaveGroup(group.id)
    }

    fun retrySend(jobId: String) = act {
        core.retrySend(jobId)
        sends.enqueue(jobId, SendStart.Retry)
    }

    fun dismissSend(jobId: String) = act { core.dismissSend(jobId) }

    /**
     * How the direct conversation with [friendId] is protected, for the friend menu;
     * null when it can't be told (offline, or a server without post-quantum support).
     */
    suspend fun encryptionWith(friendId: String): ConversationEncryption? =
        (CoreOutcome.of { core.conversationEncryption(ConversationTarget.Direct(friendId)) } as? CoreOutcome.Success)?.value

    /** Retries every paused direct whisp to [friendId] (Expo's "Send paused · Tap to retry"). */
    fun retryFriend(friendId: String) = act {
        _state.value.outbox
            .filter { it.status is OutboxStatus.Blocked && it.groupId == null && friendId in it.recipientIds }
            .forEach { job ->
                core.retrySend(job.jobId)
                sends.enqueue(job.jobId, SendStart.Retry)
            }
    }

    private fun act(onSuccess: FriendsMessage? = null, block: suspend () -> Unit) {
        viewModelScope.launch {
            when (val outcome = CoreOutcome.of(block)) {
                is CoreOutcome.Success -> onSuccess?.let { _messages.send(it) }
                is CoreOutcome.Failure -> _messages.send(FriendsMessage.Failed(outcome.error))
            }
        }
    }
}
