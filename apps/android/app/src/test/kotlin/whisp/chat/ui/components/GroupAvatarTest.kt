package whisp.chat.ui.components

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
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
    fun `two known faces keep the same diagonal after a refresh, leaving the top right free`() {
        val members = listOf(
            GroupMemberAvatar("0", null, null),
            GroupMemberAvatar("3", null, "chris"),
            GroupMemberAvatar("1", null, "alice"),
            GroupMemberAvatar("2", null, "bob"),
            GroupMemberAvatar("4", null, "drew"),
        )
        val order = mutableStateOf(members)
        compose.setContent { WhispTheme { GroupAvatar(members = order.value) } }
        fun assertPair() {
            val a = compose.onNodeWithText("A").getUnclippedBoundsInRoot()
            val b = compose.onNodeWithText("B").getUnclippedBoundsInRoot()
            assertTrue(a.left < b.left && a.top < b.top)
            compose.onNodeWithText("C").assertDoesNotExist()
            compose.onNodeWithText("D").assertDoesNotExist()
            compose.onNodeWithText("+2").assertDoesNotExist()
        }
        assertPair()
        compose.runOnIdle { order.value = members.reversed() }
        assertPair()
    }

    @Test
    fun `members without pictures show their own initials, and unknown members a person glyph`() {
        compose.setContent {
            WhispTheme {
                GroupAvatar(
                    members = listOf(
                        GroupMemberAvatar("u1", null, "alice"),
                        GroupMemberAvatar("u3", null, null),
                    ),
                )
            }
        }

        compose.onNodeWithText("A").assertExists()
        // Unknown members (not your friends) are a person glyph, never "?" (design spec 3.3).
        compose.onAllNodesWithText("?").assertCountEquals(0)
        compose.onAllNodesWithText("P").assertCountEquals(0)
    }
}
