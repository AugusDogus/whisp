package whisp.chat.feature.friends

import android.app.Application
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

/** The large title is above the list, never over it: it opens only with the list at its top. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp")
class FriendsTitleTest {
    @get:Rule
    val compose = createComposeRule()

    private val now = Instant.parse("2026-12-05T12:00:00Z")

    private val state = FriendsUiState(
        friends = (1..30).map { Friend("u$it", "friend $it", null, 0u, unreadCount = if (it == 1) 1u else 0u) },
        inbox = listOf(InboxItem("d1", "m1", "u1", "friend 1", now.minusSeconds(60), MediaKind.PHOTO)),
        loading = false,
    )

    @Test
    fun `dragging down on the collapsed bar while the list is scrolled does not open the large title over it`() {
        compose.setContent {
            WhispTheme(darkTheme = true, dynamicColor = false, reduceMotion = true) {
                FriendsScreen(state, Account("me", "Avery", null, "avery"), SnackbarHostState(), FriendsActions(), now = now)
            }
        }
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        // Scroll well down the list: the bar collapses and the search field leaves.
        compose.onRoot().performTouchInput { swipe(Offset(centerX, bottom - 200f), Offset(centerX, top + 200f), durationMillis = 400) }
        compose.onRoot().performTouchInput { swipe(Offset(centerX, bottom - 200f), Offset(centerX, top + 200f), durationMillis = 400) }
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Search friends and groups").fetchSemanticsNodes().isEmpty())

        // Back down a little, the finger starting on the collapsed bar.
        val barY = with(compose.density) { 32.dp.toPx() }
        compose.onRoot().performTouchInput { swipe(Offset(centerX, barY), Offset(centerX, barY + 400f), durationMillis = 300) }
        compose.waitForIdle()

        // The list is still scrolled, so the bar must still be collapsed: its title is the
        // small one in the top row, not the large one in the expanded row below it.
        assertTrue(compose.onAllNodesWithText("Search friends and groups").fetchSemanticsNodes().isEmpty())
        val title = title()
        val collapsedRow = with(compose.density) { 64.dp.toPx() }
        assertTrue("title at $title is the large one (root $root)", title.bottom <= collapsedRow)
    }

    @Test
    fun `scrolling the list back to its top opens the large title again`() {
        compose.setContent {
            WhispTheme(darkTheme = true, dynamicColor = false, reduceMotion = true) {
                FriendsScreen(state, Account("me", "Avery", null, "avery"), SnackbarHostState(), FriendsActions(), now = now)
            }
        }
        compose.onRoot().performTouchInput { swipe(Offset(centerX, bottom - 200f), Offset(centerX, top + 200f), durationMillis = 400) }
        compose.waitForIdle()
        repeat(3) {
            compose.onRoot().performTouchInput { swipe(Offset(centerX, centerY), Offset(centerX, bottom - 50f), durationMillis = 400) }
        }
        compose.waitForIdle()

        assertTrue(compose.onAllNodesWithText("Search friends and groups").fetchSemanticsNodes().isNotEmpty())
        val title = title()
        val collapsedRow = with(compose.density) { 64.dp.toPx() }
        assertTrue("title at $title is the small one", title.top >= collapsedRow)
    }

    @Test
    fun `pulling down past the open title still refreshes`() {
        var refreshed = 0
        compose.setContent {
            WhispTheme(darkTheme = true, dynamicColor = false, reduceMotion = true) {
                FriendsScreen(state, Account("me", "Avery", null, "avery"), SnackbarHostState(), FriendsActions(onRefresh = { refreshed += 1 }), now = now)
            }
        }
        compose.onRoot().performTouchInput { swipe(Offset(centerX, centerY - 100f), Offset(centerX, bottom - 20f), durationMillis = 500) }
        compose.waitForIdle()
        assertEquals(1, refreshed)
    }

    /** The bar's title: the topmost "Friends" (the list has a "Friends" section too). */
    private fun title() = compose.onAllNodesWithText("Friends").fetchSemanticsNodes().map { it.boundsInRoot }.minBy { it.top }
}
