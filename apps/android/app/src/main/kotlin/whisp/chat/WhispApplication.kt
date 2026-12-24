package whisp.chat

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.gif.AnimatedImageDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import whisp.chat.dev.DemoMode
import whisp.chat.observability.Observability
import whisp.chat.push.WhispNotifications

class WhispApplication : Application(), SingletonImageLoader.Factory {
    /** Created before any activity or worker runs; lives for the process. */
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // Before anything else, so crashes while building the container are reported.
        Observability.start(this)
        container = AppContainer(this)
        Observability.observe(container.core, container.applicationScope)
        container.applicationScope.launch(Dispatchers.IO) {
            WhispNotifications.createChannels(this@WhispApplication)
        }
        container.applicationScope.launch(Dispatchers.IO) {
            if (!DemoMode.previewReceipts) container.sendScheduler.installRecovery()
        }
    }

    /** Animated images (Discord's animated banners) play instead of showing their first frame. */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(AnimatedImageDecoder.Factory()) }
            .build()
}

/** The process-wide [AppContainer]. Every component runs inside [WhispApplication]. */
val Context.appContainer: AppContainer
    get() = (applicationContext as WhispApplication).container
