package whisp.chat.feature.send

import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/** Why a send job is being handed to the scheduler, which decides what happens to existing work. */
enum class SendStart {
    /** Just enqueued, or repairing a lost enqueue: keep any existing worker. */
    New,

    /**
     * The app came to the foreground: run now instead of waiting out a retry backoff,
     * but never cancel a worker that is running. Reads WorkManager's database, so
     * call it off the main thread.
     */
    Resume,

    /** Explicit user retry: replace whatever is there. */
    Retry,
}

/** Hands send jobs to the OS scheduler. */
fun interface SendScheduling {
    /** Ensures a worker runs [jobId]; [start] decides what happens to an existing one. */
    fun enqueue(jobId: String, start: SendStart)
}

/**
 * WorkManager scheduling, mirroring the Expo sender: one unique work per job
 * (`whisp-send-<job>`), network constraint, exponential backoff, `REPLACE` on user
 * retry and on foreground resume (unless running), plus a periodic recovery pass
 * for the crash window between a durable journal write and the enqueue.
 */
class SendScheduler(private val workManager: WorkManager) : SendScheduling {
    override fun enqueue(jobId: String, start: SendStart) {
        val name = "whisp-send-$jobId"
        val policy = when (start) {
            SendStart.New -> ExistingWorkPolicy.KEEP
            SendStart.Retry -> ExistingWorkPolicy.REPLACE
            SendStart.Resume -> resumePolicy(workManager.getWorkInfosForUniqueWork(name).get())
        }
        val request = OneTimeWorkRequestBuilder<SendWorker>()
            .setInputData(workDataOf(SendWorker.KEY_JOB_ID to jobId))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag(TAG)
            .build()
        workManager.enqueueUniqueWork(name, policy, request)
    }

    fun installRecovery() {
        val request = PeriodicWorkRequestBuilder<SendRecoveryWorker>(15, TimeUnit.MINUTES).build()
        workManager.enqueueUniquePeriodicWork(
            "whisp-send-recovery",
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    companion object {
        const val TAG = "whisp-send"

        /**
         * Keeps a running worker (an upload may be in flight) and one still waiting
         * for its first run (it is only waiting for the network). A worker backing
         * off after a failed run is replaced so it runs now.
         */
        internal fun resumePolicy(existing: List<WorkInfo>): ExistingWorkPolicy {
            val waitingOrRunning = existing.any { work ->
                work.state == WorkInfo.State.RUNNING ||
                    (!work.state.isFinished && work.runAttemptCount == 0)
            }
            return if (waitingOrRunning) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE
        }
    }
}
