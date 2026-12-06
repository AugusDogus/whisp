package whisp.chat.feature.send

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import whisp.chat.core.OutboxStatus
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.data.outboxSnapshots

/**
 * Removes delivered jobs from the send journal, as the Expo app forgets finished
 * uploads. Friend rows are refreshed first so the server's "Sent" replaces the
 * job's; failed and blocked jobs stay for the user to retry or dismiss.
 */
class SentJobJanitor(private val core: WhispCoreInterface) {
    fun start(scope: CoroutineScope) {
        scope.launch {
            core.outboxSnapshots().collect { items ->
                val sent = items.filter { it.status == OutboxStatus.Sent }
                if (sent.isEmpty()) return@collect
                CoreOutcome.of { core.friends() }
                sent.forEach { job -> CoreOutcome.of { core.dismissSend(job.jobId) } }
            }
        }
    }
}
