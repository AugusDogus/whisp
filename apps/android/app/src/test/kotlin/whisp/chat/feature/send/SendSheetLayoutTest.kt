package whisp.chat.feature.send

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.Friend
import java.time.Instant

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class SendSheetLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    private val now = Instant.parse("2026-12-05T12:00:00Z")
    private val friends = listOf(Friend("u1", "theo", null, 9u), Friend("u2", "mila", null, 5u))

    @Test
    fun `picking a friend leaves the faces where they were, so the next tap lands`() {
        // Seen on device: the chip row pushed the Recent faces down, and a second tap missed.
        var picker by mutableStateOf(RecipientPicker(FriendsState.Loaded(friends)))
        compose.setContent {
            Column(Modifier.fillMaxSize()) {
                SendSheetContent(
                    picker = picker,
                    onQueryChange = {},
                    onToggle = { id -> picker = picker.copy(selectedIds = picker.selectedIds + id) },
                    onToggleGroup = {},
                    onRetryFriends = {},
                    onSend = {},
                    now = now,
                )
            }
        }
        val mila = { compose.onAllNodesWithText("mila")[0].getUnclippedBoundsInRoot() }
        val before = mila()

        compose.onAllNodesWithText("theo")[0].performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Send to theo").assertExists()
        assertEquals(before, mila())
    }
}
