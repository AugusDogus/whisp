package whisp.chat.data

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import whisp.chat.core.InboxItem
import whisp.chat.core.InboxListener
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxListener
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
