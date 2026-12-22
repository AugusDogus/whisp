package whisp.chat.feature.friends

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.core.Friend
import whisp.chat.core.FriendshipStats
import whisp.chat.core.HistoryFilter
import whisp.chat.ui.theme.WhispTheme
import java.time.Instant

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-xxhdpi")
class FriendActionsTest {
    @get:Rule val compose = createComposeRule()
    private val calls = mutableListOf<String>()

    private fun menu() {
        compose.setContent {
            WhispTheme(reduceMotion = true) {
                FriendMenu(
                    Friend("fake", "Riley", null, 0u), null, "self", onDismiss = {},
                    onView = null, onSend = { calls.add("send") }, onHistory = { calls.add("history") },
                    onProfile = { calls.add("profile") }, onRetry = null,
                    onRemove = { calls.add("remove") }, onReport = { calls.add("report") }, onBlock = { calls.add("block") },
                )
            }
        }
    }

    @Test
    fun profileAndQuickActionsDoNotTriggerSafetyActions() {
        menu()
        compose.onNodeWithText("Report").assertDoesNotExist()
        compose.onNodeWithText("View profile").performClick()
        compose.onNodeWithText("Send whisp").performClick()
        compose.onNodeWithText("History").performClick()
        assertEquals(listOf("profile", "send", "history"), calls)
    }

    @Test
    fun managementExpandsAndCollapsesInPlace() {
        menu()
        compose.onNodeWithText("Manage friendship").performClick()
        compose.onNodeWithText("Report").performScrollTo().performClick()
        compose.onNodeWithText("Remove friend").performScrollTo().performClick()
        compose.onNodeWithText("Block").performScrollTo().performClick()
        compose.onNodeWithText("Manage friendship").performScrollTo().performClick()
        compose.onNodeWithText("Block").assertDoesNotExist()
        assertEquals(listOf("report", "remove", "block"), calls)
    }

    @Test
    fun nonFriendsCanBeReportedOrBlockedDirectly() {
        compose.setContent {
            WhispTheme {
                FriendshipManagement(null, onReport = {}, onBlock = {})
            }
        }
        compose.onNodeWithText("Report").assertIsDisplayed()
        compose.onNodeWithText("Block").assertIsDisplayed()
        compose.onNodeWithText("Remove friend").assertDoesNotExist()
        compose.onNodeWithText("Manage friendship").assertDoesNotExist()
    }

    @Test
    fun countsOpenMatchingDirectionsAndShowTheRecord() {
        val selected = mutableListOf<HistoryFilter>()
        compose.setContent {
            WhispTheme {
                FriendshipSummary(FriendshipStats(Instant.parse("2025-04-15T12:00:00Z"), 9u, 12u, 7u)) { selected.add(it) }
            }
        }
        compose.onNodeWithText("Friends since April 2025").assertIsDisplayed()
        compose.onNodeWithText("7 days").assertIsDisplayed()
        compose.onNodeWithText("9").performClick()
        compose.onNodeWithText("12").performClick()
        assertEquals(listOf(HistoryFilter.SENT, HistoryFilter.RECEIVED), selected)
    }
}
