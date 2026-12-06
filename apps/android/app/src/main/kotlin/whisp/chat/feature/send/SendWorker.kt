package whisp.chat.feature.send

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import whisp.chat.R
import whisp.chat.appContainer
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs one send job as a `dataSync` foreground worker so compression and the
 * upload survive the app leaving the screen. All journal and crypto work happens
 * in whisp-core; this class only adapts [SendLoop] to WorkManager.
 */
class SendWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val jobId = inputData.getString(KEY_JOB_ID) ?: return Result.failure()
        val core = applicationContext.appContainer.core
        try {
            setForeground(getForegroundInfo())
        } catch (_: IllegalStateException) {
            // Android 12+ can refuse a foreground start from the background; the
            // work still runs within WorkManager's normal execution window.
        }
        // REPLACE (user retry) can start a new worker while the cancelled one is
        // still inside a blocking compression or transfer: serialize per job.
        val result = jobLocks.computeIfAbsent(jobId) { Mutex() }.withLock {
            SendLoop(core, SerialMediaCompressor(applicationContext), HttpTransferClient).run(jobId)
        }
        return when (result) {
            SendRunResult.RetryLater -> Result.retry()
            SendRunResult.Finished, SendRunResult.WaitForUser, SendRunResult.WaitForSignIn -> Result.success()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                applicationContext.getString(R.string.send_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(applicationContext.getString(R.string.send_notification_title))
            .setProgress(0, 0, true)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        const val KEY_JOB_ID = "jobId"
        private val jobLocks = ConcurrentHashMap<String, Mutex>()
        private const val CHANNEL_ID = "whisp-send"
        private const val NOTIFICATION_ID = 9420
    }
}
