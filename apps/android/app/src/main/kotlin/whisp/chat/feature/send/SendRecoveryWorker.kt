package whisp.chat.feature.send

import whisp.chat.observability.Observability
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import whisp.chat.appContainer
import whisp.chat.core.CoreException
import whisp.chat.core.OutboxStatus

/** Reschedules every unfinished job, repairing an enqueue lost to a crash. */
class SendRecoveryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = applicationContext.appContainer
        return try {
            container.core.outbox()
                .filter { it.status is OutboxStatus.Sending }
                // Only repairs missing work: a job backing off keeps its backoff.
                .forEach { container.sendScheduler.enqueue(it.jobId, SendStart.New) }
            Result.success()
        } catch (e: CoreException.ProtectedDataUnavailable) {
            Result.retry()
        } catch (e: CoreException.Network) {
            Result.retry()
        } catch (e: CoreException) {
            // Signed out, not implemented yet, or storage trouble: the next
            // foreground start reschedules from the outbox.
            Observability.record(e, "send recovery")
            Result.success()
        }
    }
}
