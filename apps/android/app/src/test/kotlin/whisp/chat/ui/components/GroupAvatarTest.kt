package whisp.chat.ui.components

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.core.GroupMemberAvatar
import whisp.chat.ui.theme.WhispTheme

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class GroupAvatarTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `members without pictures show their own initials, and unknown members a person glyph`() {
        compose.setContent {
            WhispTheme {
                GroupAvatar(
                    name = "pq crew",
                    members = listOf(
                        GroupMemberAvatar("u1", null, "alice"),
                        GroupMemberAvatar("u2", null, "bob"),
                        GroupMemberAvatar("u3", null, null),
                    ),
                )
            }
        }

        compose.onNodeWithText("A").assertExists()
        compose.onNodeWithText("B").assertExists()
        // Unknown members (not your friends) are a person glyph, never "?" (design spec 3.3).
        compose.onAllNodesWithText("?").assertCountEquals(0)
        compose.onAllNodesWithText("P").assertCountEquals(0)
    }
}
