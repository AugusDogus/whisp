package whisp.chat.feature.viewer

import android.app.Application
import android.os.Looper
import android.view.View
import androidx.annotation.OptIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class DisplayedVideoTest {
    @get:Rule
    val compose = createComposeRule()

    private val player = FakePlayer()
    private val owner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }
    private var shown by mutableStateOf(true)
    private var advances = 0
    private lateinit var view: View

    private fun show() {
        compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                // The viewer advances on a tap anywhere.
                Box(Modifier.clickable { advances++ }) {
                    if (shown) DisplayedVideo(File("/whisp.mp4"), "Video", {}, {}, createPlayer = { player })
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `leaving the app stops the player while the viewer is still composed`() {
        show()
        assertEquals(0, player.stops)
        compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.CREATED }
        assertEquals(1, player.stops)
    }

    @Test
    fun `the screen stays on only while a video plays`() {
        show()
        assertEquals(true, view.keepScreenOn)
        compose.runOnUiThread { player.unplugHeadphones() }
        compose.waitForIdle()
        assertEquals(false, view.keepScreenOn)
        compose.runOnUiThread { player.play() }
        compose.waitForIdle()
        assertEquals(true, view.keepScreenOn)
        shown = false
        compose.waitForIdle()
        assertEquals(false, view.keepScreenOn)
    }

    @Test
    fun `a tap plays a paused video again instead of moving on`() {
        show()
        compose.onNodeWithContentDescription("Play video").assertDoesNotExist()
        compose.runOnUiThread { player.unplugHeadphones() }
        compose.onNodeWithContentDescription("Play video").performClick()
        compose.waitForIdle()
        assertEquals(true, player.playWhenReady)
        assertEquals(0, advances)
        compose.onNodeWithContentDescription("Play video").assertDoesNotExist()
    }
}

/** Plays nothing, but pauses and stops like a real player. */
@OptIn(UnstableApi::class)
private class FakePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
    var stops = 0
        private set
    private var playing = false
    private var reason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST

    fun unplugHeadphones() {
        playing = false
        reason = Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
        invalidateState()
    }

    override fun getState(): State = State.Builder()
        .setAvailableCommands(
            Player.Commands.Builder()
                .addAll(Player.COMMAND_PLAY_PAUSE, Player.COMMAND_STOP, Player.COMMAND_RELEASE)
                .build(),
        )
        .setPlayWhenReady(playing, reason)
        .build()

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        playing = playWhenReady
        reason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        stops++
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()
}
