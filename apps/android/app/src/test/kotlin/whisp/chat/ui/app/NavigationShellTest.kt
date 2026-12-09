package whisp.chat.ui.app

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.Account
import whisp.chat.ui.theme.WhispTheme

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp")
class NavigationShellTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `the camera's transparent bar leaving the camera for the viewer never turns into the light docked bar`() {
        var chrome by mutableStateOf(ChromeMode.Paged)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            WhispTheme(darkTheme = false, dynamicColor = false, reduceMotion = false) {
                NavigationShell(
                    selected = TopLevel.Camera,
                    chrome = chrome,
                    unreadCount = 0,
                    account = Account("me", "Augie", null, "augie"),
                    onSelect = {},
                    overMedia = { 1f },
                ) {
                    Box(Modifier.fillMaxSize().background(Color.Black))
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)

        chrome = ChromeMode.Hidden
        repeat(3) {
            compose.mainClock.advanceTimeByFrame()
            val pixels = compose.onRoot().captureToImage().toPixelMap()
            // Bottom left, inside the bar but away from its icons.
            val bar = pixels[8, pixels.height - 24]
            assertTrue("bar pixel $bar is light", bar.luminance() < 0.2f)
        }
    }

    @Test
    fun `the viewer covering the camera takes the bar away at once, so no tab draws over it`() {
        var chrome by mutableStateOf(ChromeMode.Paged)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            WhispTheme(darkTheme = false, dynamicColor = false, reduceMotion = false) {
                NavigationShell(
                    selected = TopLevel.Camera,
                    chrome = chrome,
                    unreadCount = 0,
                    account = Account("me", "Augie", null, "augie"),
                    onSelect = {},
                    overMedia = { 1f },
                ) {
                    Box(Modifier.fillMaxSize().background(Color.Black))
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)

        chrome = ChromeMode.Covered
        // The frame that first composes the viewer on top.
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        val brightest = (pixels.height - 240 until pixels.height).maxOf { y ->
            (0 until pixels.width).maxOf { x -> pixels[x, y].luminance() }
        }
        assertTrue("a tab still draws over the viewer (luminance $brightest)", brightest < 0.05f)
    }
}
