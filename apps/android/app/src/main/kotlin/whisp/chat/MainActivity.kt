package whisp.chat

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import whisp.chat.core.parseAddFriendLink
import whisp.chat.core.parseNotification
import whisp.chat.data.SignalPreference
import whisp.chat.dev.DemoMode
import whisp.chat.feature.camera.editor.prefetchEmotesOnLaunch
import whisp.chat.ui.theme.SignalColor
import whisp.chat.feature.camera.VolumeShutter
import whisp.chat.push.WhispNotifications
import whisp.chat.ui.app.WhispApp
import whisp.chat.ui.theme.WhispTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // The Expo splash on every version (Android 10 and 11 included), then Theme.Whisp.
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // A recreated activity still carries the original intent; it was handled then.
        if (savedInstanceState == null) handleAuthCallback(intent)
        setContent {
            val preference by appContainer.preferences.signalPreference.collectAsStateWithLifecycle()
            val personal by appContainer.personalSignal.hue.collectAsStateWithLifecycle()
            val signal = when (preference) {
                SignalPreference.MyColor -> SignalColor.Personal(personal)
                SignalPreference.MatchWallpaper -> SignalColor.Wallpaper
            }
            WhispTheme(signal = signal) { WhispApp(appContainer) }
        }
        if (!DemoMode.previewReceipts) prefetchEmotesOnLaunch(applicationContext)
    }

    /**
     * Light and dark switch in place (the manifest handles uiMode): Compose
     * recomposes from the new configuration instead of the activity being torn
     * down and redrawn through a black frame. The bar scrims follow here.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        enableEdgeToEdge()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAuthCallback(intent)
    }

    /** Volume keys take a photo while the viewfinder is on screen. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = VolumeShutter.onKeyEvent(event) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = VolumeShutter.onKeyEvent(event) || super.onKeyUp(keyCode, event)

    override fun onStart() {
        super.onStart()
        appContainer.bootstrapper.onForeground()
        appContainer.updates.check()
    }

    override fun onStop() {
        appContainer.notificationOpens.onStop(isChangingConfigurations)
        appContainer.bootstrapper.onBackground()
        super.onStop()
    }

    /** Auth redirects, friend links, developer sign-in tokens (debug), and tapped notifications. */
    private fun handleAuthCallback(intent: Intent) {
        appContainer.developerSignIn?.let { dev ->
            dev.sessionToken(intent)?.let(dev::signIn)
        }
        // Recents relaunches a finished task with the intent that started it; it was handled then.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        WhispNotifications.payload(intent)?.let { payload ->
            parseNotification(payload)?.let(appContainer::openNotification)
            intent.removeExtra(WhispNotifications.EXTRA_PAYLOAD)
        }
        val data = intent.data ?: return
        parseAddFriendLink(data.toString())?.let { username ->
            appContainer.openFriendLink(username)
            return
        }
        appContainer.authCallbacks.offer(data.scheme, data.toString())
    }
}
