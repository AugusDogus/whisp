package whisp.chat.feature.friends

import android.app.Application
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.Friend
import whisp.chat.core.MediaKind
import whisp.chat.ui.theme.WhispTheme

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class NewRailScrollTest {
    @get:Rule
    val compose = createComposeRule()

    private val now = Instant.parse("2026-12-05T12:00:00Z")
    private var items by mutableStateOf(List(8) { i -> face("friend$i") })

    private fun face(name: String) = RailItem.FromFriend(Friend(name, name, null, 0u, unreadCount = 1u), 1, MediaKind.PHOTO, now)

    private fun showRail() = compose.setContent {
        WhispTheme(reduceMotion = true) { NewRail(items, FriendsActions(), Modifier.width(360.dp)) }
    }

    private fun receive() = compose.runOnIdle { items = listOf(face("newest")) + items }

    private fun assertFace(label: String, displayed: Boolean) {
        val node = compose.onNodeWithContentDescription(label, substring = true)
        if (displayed) node.assertIsDisplayed() else node.assertIsNotDisplayed()
    }

    @Test
    fun `a new sender appears on a full rail at rest`() {
        showRail()
        receive()
        assertFace("newest", displayed = true)
    }

    @Test
    fun `a new sender leaves a scrolled rail where it is`() {
        showRail()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(3)
        receive()
        assertFace("friend3", displayed = true)
        assertFace("newest", displayed = false)
    }
}
