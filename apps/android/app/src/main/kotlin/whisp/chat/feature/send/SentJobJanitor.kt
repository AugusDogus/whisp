package whisp.chat.feature.send

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxStatus
import whisp.chat.core.RecipientStatus
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.data.outboxSnapshots
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Removes delivered jobs from the send journal, as the Expo app forgets finished
 * uploads. Friend rows are refreshed first so the server's "Sent" replaces the
 * job's; failed and blocked jobs stay for the user to retry or dismiss.
 *
 * A job that skipped friends (they need to update whisp) stays for [partialHold]
 * first, so their rows show the failed send like Expo's partial delivery does.
 */
class SentJobJanitor(
    private val core: WhispCoreInterface,
    private val partialHold: Duration = 60.seconds,
) {
    fun start(scope: CoroutineScope) {
        val held = mutableSetOf<String>()
        scope.launch {
            core.outboxSnapshots().collect { items ->
                val sent = items.filter { it.status == OutboxStatus.Sent }
                if (sent.isEmpty()) return@collect
                val (partial, complete) = sent.partition { it.skippedAnyone }
                if (complete.isNotEmpty()) CoreOutcome.of("friends") { core.friends() }
                complete.forEach { job -> CoreOutcome.of("dismissSend") { core.dismissSend(job.jobId) } }
                partial.filter { held.add(it.jobId) }.forEach { job ->
                    scope.launch {
                        delay(partialHold)
                        CoreOutcome.of("friends") { core.friends() }
                        CoreOutcome.of("dismissSend") { core.dismissSend(job.jobId) }
                    }
                }
            }
        }
    }
}

/** A sent direct whisp that left out friends who cannot receive whisps yet. */
val OutboxItem.skippedAnyone: Boolean get() = recipients.any { it.status == RecipientStatus.SKIPPED }
