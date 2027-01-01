package whisp.chat.data

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import whisp.chat.core.Friend
import whisp.chat.core.FriendRequest
import whisp.chat.core.FriendRequestsListener
import whisp.chat.core.FriendsListener
import whisp.chat.core.GroupInboxListener
import whisp.chat.core.GroupSummary
import whisp.chat.core.GroupsListener
import whisp.chat.core.InboxCounts
import whisp.chat.core.InboxCountsListener
import whisp.chat.core.InboxItem
import whisp.chat.core.InboxListener
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxListener
import whisp.chat.core.ReplayableFriend
import whisp.chat.core.ReplaysListener
import whisp.chat.core.SessionListener
import whisp.chat.core.SessionState
import whisp.chat.core.WhispCoreInterface

// Core listeners fire on Rust-owned threads. These flows hand each value to the
// collector's dispatcher and keep only the newest one if the collector is slow:
// every callback carries a full snapshot, so intermediate values can be dropped.

/** Current session state, then every distinct change. */
fun WhispCoreInterface.sessionStates(): Flow<SessionState> = callbackFlow {
    val subscription = subscribeSession(object : SessionListener {
        override fun onSessionChanged(state: SessionState) {
            trySend(state)
        }
    })
    awaitClose { subscription.close() }
}.conflate()

/** Last outbox snapshot (if any), then every change. */
fun WhispCoreInterface.outboxSnapshots(): Flow<List<OutboxItem>> = callbackFlow {
    val subscription = subscribeOutbox(object : OutboxListener {
        override fun onOutboxChanged(items: List<OutboxItem>) {
            trySend(items)
        }
    })
    awaitClose { subscription.close() }
}.conflate()

/** Last inbox snapshot (if any), then every change. */
fun WhispCoreInterface.inboxSnapshots(): Flow<List<InboxItem>> = callbackFlow {
    val subscription = subscribeInbox(object : InboxListener {
        override fun onInboxChanged(items: List<InboxItem>) {
            trySend(items)
        }
    })
    awaitClose { subscription.close() }
}.conflate()

/** Last friend rows (if any), then every change. */
fun WhispCoreInterface.friendSnapshots(): Flow<List<Friend>> = callbackFlow {
    val subscription = subscribeFriends(object : FriendsListener {
        override fun onFriendsChanged(friends: List<Friend>) {
            trySend(friends)
        }
    })
    awaitClose { subscription.close() }
}.conflate()

/** Last incoming friend requests (if any), then every change. */
fun WhispCoreInterface.friendRequestSnapshots(): Flow<List<FriendRequest>> = callbackFlow {
    val subscription = subscribeFriendRequests(object : FriendRequestsListener {
        override fun onFriendRequestsChanged(requests: List<FriendRequest>) {
            trySend(requests)
        }
    })
    awaitClose { subscription.close() }
}.conflate()

/** Last groups (if any), then every change. */
fun WhispCoreInterface.groupSnapshots(): Flow<List<GroupSummary>> = callbackFlow {
    val subscription = subscribeGroups(object : GroupsListener {
        override fun onGroupsChanged(groups: List<GroupSummary>) {
            trySend(groups)
        }
    })
    awaitClose { subscription.close() }
}.conflate()

/**
 * [groupId]'s unread whisps (newest first): the last known list (if any), then every
 * change. Fails with the [whisp.chat.core.CoreException] `subscribeGroupInbox` throws.
 */
fun WhispCoreInterface.groupInboxSnapshots(groupId: String): Flow<List<InboxItem>> = callbackFlow {
    val subscription = subscribeGroupInbox(groupId, object : GroupInboxListener {
        override fun onGroupInboxChanged(items: List<InboxItem>) {
            trySend(items)
        }
    })
    awaitClose { subscription.close() }
}.conflate()

/** Badge counts: current value, then every change. */
fun WhispCoreInterface.inboxCountSnapshots(): Flow<InboxCounts> = callbackFlow {
    val subscription = subscribeInboxCounts(object : InboxCountsListener {
        override fun onInboxCountsChanged(counts: InboxCounts) {
            trySend(counts)
        }
    })
    awaitClose { subscription.close() }
}.conflate()

/** Friends with active 2-minute replay batches: current value, then every change. */
fun WhispCoreInterface.replaySnapshots(): Flow<List<ReplayableFriend>> = callbackFlow {
    val subscription = subscribeReplays(object : ReplaysListener {
        override fun onReplaysChanged(items: List<ReplayableFriend>) {
            trySend(items)
        }
    })
    awaitClose { subscription.close() }
}.conflate()
