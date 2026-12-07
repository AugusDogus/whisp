package whisp.chat.ui.app

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class ViewerTransitionsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `the viewer opens dark from its first frame, never fading over the light window`() {
        val ink = Color(0xFF140D0B)
        val stack = mutableStateListOf<String>("camera")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            // The light window beneath every screen.
            Box(Modifier.fillMaxSize().background(Color.White)) {
                NavDisplay(
                    backStack = stack,
                    onBack = { stack.removeAt(stack.lastIndex) },
                    entryProvider = { key ->
                        when (key) {
                            "viewer" -> NavEntry(key, metadata = ViewerTransitions) { Box(Modifier.fillMaxSize().background(ink)) }
                            else -> NavEntry(key) { Box(Modifier.fillMaxSize().background(Color.Black)) }
                        }
                    },
                )
            }
        }
        compose.mainClock.advanceTimeBy(1_000)

        stack.add("viewer")
        // Through the whole arrival, not only its first frames.
        repeat(30) {
            compose.mainClock.advanceTimeByFrame()
            val pixels = compose.onRoot().captureToImage().toPixelMap()
            listOf(pixels[4, 4], pixels[pixels.width / 2, pixels.height / 2]).forEach { pixel ->
                assertTrue("frame ${it + 1}: pixel $pixel is pale", pixel.luminance() < 0.02f)
            }
        }
    }
}
