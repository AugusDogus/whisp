package whisp.chat.ui.app

import android.app.Application
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onParent
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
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
class FloatingNavBarTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `the space kept for the bar is the bar's drawn height`() {
        // The camera places its shutter from this space on its first frame, so it must
        // match the bar exactly rather than wait for a measurement.
        var space = 0.dp
        var height = 0.dp
        compose.setContent {
            WhispTheme(darkTheme = true, dynamicColor = false, reduceMotion = false) {
                NavigationShell(
                    selected = TopLevel.Friends,
                    chrome = ChromeMode.Paged,
                    unreadCount = 0,
                    account = Account("me", "Augie", null, "augie"),
                    onSelect = {},
                    pagePosition = { 0f },
                ) {
                    space = LocalNavigationBarSpace.current
                    BoxWithConstraints(Modifier.fillMaxSize()) { height = maxHeight }
                }
            }
        }
        compose.waitForIdle()
        // A tab is 4dp inside the capsule's top.
        val tabTop = compose.onNodeWithText("Friends").onParent().getUnclippedBoundsInRoot().top
        assertEquals((height - (tabTop - 4.dp)).value, space.value, 0.5f)
    }
}
