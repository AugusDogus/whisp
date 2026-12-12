package whisp.chat.feature.send

import android.content.res.Resources
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import whisp.chat.core.FailureReason
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxStatus
import whisp.chat.core.RecipientStatus
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.FailureCopy
import whisp.chat.data.friendSnapshots
import whisp.chat.data.outboxSnapshots

/** What a background send tells the user, like the Expo app's send toasts. */
sealed interface SendNotice {
    /** A sent whisp left out friends who cannot get whisps until they update whisp. */
    data class NeedsUpdate(val names: List<String>) : SendNotice

    /** A send paused ([paused]) or failed for [failure]. */
    data class Stopped(val failure: FailureReason, val paused: Boolean, val names: List<String>) : SendNotice

    /** [names] hold every affected friend's name, or none when any is unknown. */
    fun message(resources: Resources): String = when (this) {
        is NeedsUpdate -> FailureCopy.needsUpdate(resources, names)
        is Stopped -> FailureCopy.send(resources, failure, paused, names)
    }

    companion object {
        /**
         * Notices for [items] given each job's status kind when last seen ([seen],
         * updated in place). A paused or failed job is announced when it changes into
         * that state, so the first snapshot only records them; a partly delivered job
         * is announced once whenever it is first seen.
         */
        fun diff(seen: MutableMap<String, String>, first: Boolean, items: List<OutboxItem>, nameOf: (String) -> String?): List<SendNotice> =
            items.mapNotNull { item ->
                val kind = item.status.kind()
                val changed = seen.put(item.jobId, kind) != kind
                if (!changed) return@mapNotNull null
                when (val status = item.status) {
                    OutboxStatus.Sent -> item.recipients
                        .filter { it.status == RecipientStatus.SKIPPED }
                        .map { it.userId }
                        .takeIf { it.isNotEmpty() }
                        ?.let { NeedsUpdate(FailureCopy.knownNames(it, nameOf)) }
                    is OutboxStatus.Blocked -> if (first) null else Stopped(status.failure, paused = true, names = names(item, status.failure, nameOf))
                    is OutboxStatus.Failed -> if (first) null else Stopped(status.failure, paused = false, names = names(item, status.failure, nameOf))
                    is OutboxStatus.Sending -> null
                }
            }

        private fun OutboxStatus.kind(): String = when (this) {
            is OutboxStatus.Sending -> "sending"
            is OutboxStatus.Blocked -> "blocked"
            OutboxStatus.Sent -> "sent"
            is OutboxStatus.Failed -> "failed"
        }

        private fun names(item: OutboxItem, failure: FailureReason, nameOf: (String) -> String?): List<String> =
            if (failure == FailureReason.RECIPIENT_UPDATE_REQUIRED && item.groupId == null) {
                FailureCopy.knownNames(item.recipientIds, nameOf)
            } else {
                emptyList()
            }
    }
}

/**
 * Turns outbox changes into [SendNotice]s for whichever screen shows them next:
 * each notice is delivered to one collector, and waits while no screen collects.
 */
class SendNotices(private val core: WhispCoreInterface) {
    private val channel = Channel<SendNotice>(Channel.BUFFERED)
    val notices: Flow<SendNotice> = channel.receiveAsFlow()

    /** Friend names by id, written and read on different threads. */
    @Volatile
    private var names = emptyMap<String, String>()

    fun start(scope: CoroutineScope) {
        scope.launch { core.friendSnapshots().collect { friends -> names = friends.associate { it.id to it.name } } }
        scope.launch {
            val seen = mutableMapOf<String, String>()
            var first = true
            core.outboxSnapshots().collect { items ->
                SendNotice.diff(seen, first, items) { names[it] }.forEach { channel.trySend(it) }
                seen.keys.retainAll(items.map { it.jobId }.toSet())
                first = false
            }
        }
    }
}
