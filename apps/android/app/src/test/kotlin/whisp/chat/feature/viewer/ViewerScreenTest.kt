package whisp.chat.feature.viewer

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.MediaKind
import whisp.chat.core.OpenedWhisp

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class ViewerScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `acknowledges only once the photo has fully faded in`() {
        var state: ViewerUiState by mutableStateOf(ViewerUiState.Opening(ViewerPosition(0, 1)))
        var drawn = 0
        var acknowledged = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ViewerScreen(
                state = state,
                items = listOf(ViewerItem("d1", "u1", "Avery")),
                onDrawn = { id -> if (id == "d1") drawn += 1 },
                onDisplayed = { id -> if (id == "d1") acknowledged += 1 },
                onNext = {},
                onClose = {},
                onRetry = {},
                // Decoded and drawn on its first frame.
                image = { _, _, displayed -> LaunchedEffect(Unit) { displayed() } },
            )
        }
        compose.mainClock.advanceTimeBy(1_000)

        state = ViewerUiState.Showing(OpenedWhisp("d1", "m1", "u1", MediaKind.PHOTO, "/whisp.jpg"), ViewerPosition(0, 1))
        // Decoding and drawing take a few frames; the fade-in takes longer.
        repeat(8) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(1, drawn)
        assertEquals(0, acknowledged)

        compose.mainClock.advanceTimeBy(2_000)
        assertEquals(1, acknowledged)
    }

    @Test
    fun `tapping past a last whisp that is still opening keeps the backdrop while the viewer leaves`() {
        // Only a photo burns away over the screen beneath; anything else leaves on
        // its ink backdrop, never a frame of the bare window.
        var state: ViewerUiState by mutableStateOf(ViewerUiState.Opening(ViewerPosition(0, 1)))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Color.White)) {
                ViewerScreen(
                    state = state,
                    items = listOf(ViewerItem("d1", "u1", "Avery")),
                    onDrawn = {},
                    onDisplayed = {},
                    onNext = { state = ViewerUiState.Closed },
                    onClose = {},
                    onRetry = {},
                )
            }
        }
        compose.mainClock.advanceTimeBy(1_000)

        compose.onRoot().performClick()
        compose.mainClock.advanceTimeBy(100)

        val pixels = compose.onRoot().captureToImage().toPixelMap()
        assertNotEquals(Color.White, pixels[4, pixels.height - 4])
    }
}
