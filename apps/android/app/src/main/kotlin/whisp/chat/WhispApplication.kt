package whisp.chat

import android.app.Application
import android.content.Context
import androidx.work.WorkManager
import whisp.chat.migration.LegacyWork
import whisp.chat.push.WhispNotifications

class WhispApplication : Application() {
    /** Created before any activity or worker runs; lives for the process. */
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Before any native work: the Expo app's work holds the same unique names.
        LegacyWork.cancel(WorkManager.getInstance(this))
        container.sendScheduler.installRecovery()
        WhispNotifications.createChannels(this)
    }
}

/** The process-wide [AppContainer]. Every component runs inside [WhispApplication]. */
val Context.appContainer: AppContainer
    get() = (applicationContext as WhispApplication).container
