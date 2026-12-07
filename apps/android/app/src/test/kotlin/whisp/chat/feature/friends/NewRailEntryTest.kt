package whisp.chat.feature.friends

import android.app.Application
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.Account
import whisp.chat.core.Friend
import whisp.chat.core.InboxItem
import whisp.chat.core.MediaKind
import whisp.chat.ui.theme.WhispTheme
import java.time.Instant

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class NewRailEntryTest {
    @get:Rule
    val compose = createComposeRule()

    private val now = Instant.parse("2026-12-05T12:00:00Z")

    private val state = FriendsUiState(
        friends = listOf(Friend("u1", "maya", null, 4u, unreadCount = 1u)),
        inbox = listOf(InboxItem("d1", "m1", "u1", "maya", now.minusSeconds(60), MediaKind.PHOTO)),
        loading = false,
    )

    @Test
    fun `faces already on the rail are shown at once when the screen comes back`() {
        // Coming back from the viewer composes Friends again (navigation keeps only its
        // saved state): staggering the faces in again left "New" over an empty band.
        var onScreen by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val saved = rememberSaveableStateHolder()
            WhispTheme(darkTheme = false, dynamicColor = false, reduceMotion = false) {
                if (onScreen) {
                    saved.SaveableStateProvider("friends") {
                        FriendsScreen(state, Account("me", "leo", null, "leo"), SnackbarHostState(), FriendsActions(), now = now)
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(3_000)
        val shown = faceCenter()

        compose.runOnUiThread {
            onScreen = false
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnUiThread {
            onScreen = true
            Snapshot.sendApplyNotifications()
        }
        // Composed, laid out and drawn: not yet long enough for any entrance.
        repeat(4) { compose.mainClock.advanceTimeByFrame() }

        assertEquals(shown, faceCenter())
    }

    private fun faceCenter(): androidx.compose.ui.graphics.Color {
        val face = compose.onAllNodesWithContentDescription("maya", substring = true).onFirst().fetchSemanticsNode().boundsInRoot
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        return pixels[face.center.x.toInt(), (face.top + face.height / 3).toInt()]
    }
}
