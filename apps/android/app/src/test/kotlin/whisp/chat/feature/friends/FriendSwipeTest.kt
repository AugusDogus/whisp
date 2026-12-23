package whisp.chat.feature.friends

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.core.Account
import whisp.chat.core.Friend
import whisp.chat.core.FriendHistoryEntry
import whisp.chat.core.FriendHistoryPage
import whisp.chat.core.HistoryFilter
import whisp.chat.ui.app.HomePager
import whisp.chat.ui.app.Navigator
import whisp.chat.ui.app.Route
import whisp.chat.ui.app.TopLevel
import whisp.chat.feature.send.SendTarget
import whisp.chat.ui.theme.WhispTheme
import java.time.Instant

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-xxhdpi")
class FriendSwipeTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private lateinit var history: HistoryNavigation
    private lateinit var pager: PagerState
    private lateinit var back: OnBackPressedDispatcher
    private val navigator = Navigator(TopLevel.entries.associateWith { mutableListOf(it.root) }).apply {
        select(TopLevel.Friends)
    }

    private fun showFriends(count: Int = 3, still: Boolean = true) {
        val friends = (1..count).map { Friend("u$it", "friend $it", null, 0u, unreadCount = if (it == 1) 1u else 0u) }
        val actions = FriendsActions(
            onFriendMenu = { calls.add("menu ${it.id}") },
            onOpenWhisps = { friend, _ -> calls.add("open ${friend.id}") },
            onSendTo = { calls.add("send ${it.id}") },
        )
        compose.setContent {
            back = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            WhispTheme(reduceMotion = still) {
                pager = rememberPagerState { TopLevel.entries.size }
                HistoryPages(
                    enabled = navigator.top == Route.Friends && pager.settledPage == TopLevel.Friends.ordinal,
                    composing = navigator.composingFromHistory,
                    onSendTo = navigator::openHistoryCamera,
                    onProfile = { calls.add("profile ${it.id}") },
                    source = testHistory { id, _, _ ->
                        val receipt = FriendHistoryEntry("sent", true, Instant.EPOCH, Instant.EPOCH)
                        FriendHistoryPage(if (id == "u1") 12u else 3u, 5u, listOf(receipt), null)
                    },
                ) {
                    history = requireNotNull(LocalHistoryNavigation.current)
                    HomePager(pager, swipeable = true, onBack = null) { tab ->
                        if (tab == TopLevel.Friends) {
                            FriendsScreen(
                                FriendsUiState(friends = friends, loading = false), Account("me", "Avery", null, "avery"),
                                SnackbarHostState(), actions, now = Instant.EPOCH,
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun historyHeaderOpensTheSameProfileWithoutViewing() {
        showFriends()
        compose.onNodeWithText("friend 1").performTouchInput { swipeRight() }
        compose.onNodeWithText("12 sent · 5 received").performClick()
        compose.runOnIdle { assertEquals(listOf("profile u1"), calls) }
    }

    @Test
    fun profileFilterDoesNotCarryOverToTheNextSwipe() {
        showFriends()
        val friend = Friend("u1", "friend 1", null, 0u)
        compose.runOnIdle { history.open(friend, HistoryFilter.RECEIVED) }
        compose.onNodeWithText("Received").assertIsSelected()
        compose.runOnIdle { back.onBackPressed() }
        compose.onNodeWithText("friend 1").performTouchInput { swipeRight() }
        compose.onNodeWithContentDescription("Show history filters").performClick()
        compose.onNodeWithText("All").assertIsSelected()
    }

    @Test
    fun rightOpensHistoryWithoutViewingAndLeftStillPagesToCamera() {
        showFriends()
        val row = compose.onNodeWithText("friend 1")
        row.performTouchInput { swipeRight() }
        compose.runOnIdle {
            assertEquals(emptyList<String>(), calls)
            assertEquals(TopLevel.Friends.ordinal, pager.settledPage)
        }
        compose.onNodeWithText("12 sent · 5 received").assertIsDisplayed()
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.onNodeWithContentDescription("Show history filters").assertDoesNotExist()
        row.assertIsDisplayed().performTouchInput { swipeLeft() }
        compose.runOnIdle {
            assertEquals(TopLevel.Camera.ordinal, pager.settledPage)
            assertEquals(emptyList<String>(), calls)
        }
    }

    @Test
    fun sendFromHistorySkipsUnreadAndCancelKeepsTheFilter() {
        showFriends()
        compose.onNodeWithText("friend 1").performTouchInput { swipeRight() }
        compose.onNodeWithContentDescription("Show history filters").performClick()
        compose.onNodeWithText("Sent").performClick()
        compose.onNodeWithText("Opened").performClick()
        val details = compose.onNodeWithText("Sent ", substring = true)
        details.assertIsDisplayed()
        val send = compose.onNodeWithText("Send whisp")
        send.assertIsDisplayed().performClick()
        send.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(emptyList<String>(), calls)
            assertEquals(Route.Camera, navigator.top)
            assertEquals(SendTarget.Friend("u1", "friend 1"), navigator.cameraTarget.value)
            navigator.cancelHistoryCamera()
        }
        compose.onNodeWithText("Sent").assertIsSelected()
        details.assertIsDisplayed()
        send.assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(Route.Camera, navigator.top)
            navigator.clearCameraTarget()
        }
        compose.onNodeWithContentDescription("Hide history filters").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(null, navigator.cameraTarget.value)
            assertEquals(false, navigator.composingFromHistory)
        }
    }

    @Test
    fun systemBackReturnsToFriendsWithoutAHeaderBackButton() {
        showFriends()
        compose.onNodeWithText("friend 1").performTouchInput { swipeRight() }
        compose.onNodeWithContentDescription("Show history filters").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").assertDoesNotExist()
        compose.runOnIdle { back.onBackPressed() }
        compose.onNodeWithContentDescription("Show history filters").assertDoesNotExist()
        compose.onNodeWithText("friend 2").assertIsDisplayed()
    }

    @Test
    fun aPeekMovesTheWholeListThenReturnsToTheSamePlace() {
        showFriends(still = false)
        val first = compose.onNodeWithText("friend 1")
        val second = compose.onNodeWithText("friend 2")
        val before = second.fetchSemanticsNode().positionInRoot
        first.performTouchInput {
            down(centerLeft)
            moveTo(center)
        }
        val during = second.fetchSemanticsNode().positionInRoot
        org.junit.Assert.assertTrue(during.x - before.x > 100f)
        compose.onNodeWithContentDescription("Show history filters").assertIsDisplayed()
        compose.onRoot().performTouchInput {
            moveTo(Offset(16f, requireNotNull(currentPosition()).y))
            up()
        }
        compose.onNodeWithContentDescription("Show history filters").assertDoesNotExist()
        assertEquals(before, second.fetchSemanticsNode().positionInRoot)
        compose.runOnIdle { assertEquals(emptyList<String>(), calls) }
    }

    @Test
    fun verticalDragScrollsWithoutOpeningHistory() {
        showFriends(count = 20)
        val row = compose.onNodeWithText("friend 1")
        row.performTouchInput { swipe(center, center + Offset(width * .1f, -height * 4f)) }
        row.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(TopLevel.Friends.ordinal, pager.settledPage)
            assertEquals(emptyList<String>(), calls)
        }
    }

    @Test
    fun tapsStillOpenUnreadOrStartASend() {
        showFriends()
        compose.onNodeWithText("friend 1").performTouchInput { click() }
        compose.onNodeWithText("friend 2").performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf("open u1", "send u2"), calls) }
    }

    @Test
    fun shortAndReversedSwipesCancelAndLongPressStillOpensMenu() {
        showFriends()
        val row = compose.onNodeWithText("friend 2")
        row.performTouchInput { swipe(center, center + Offset(width * .1f, 0f)) }
        row.performTouchInput {
            down(centerLeft)
            moveTo(center)
            moveTo(centerLeft)
            up()
        }
        compose.onNodeWithContentDescription("Show history filters").assertDoesNotExist()
        row.performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(listOf("menu u2"), calls) }
    }
}
