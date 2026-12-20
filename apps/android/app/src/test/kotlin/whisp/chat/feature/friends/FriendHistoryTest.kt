package whisp.chat.feature.friends

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.Friend
import whisp.chat.core.FriendHistoryEntry
import whisp.chat.core.FriendHistoryPage
import whisp.chat.core.HistoryFilter
import whisp.chat.data.CoreOutcome
import whisp.chat.data.UiError
import whisp.chat.ui.theme.WhispTheme

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class FriendHistoryTest {
    @get:Rule
    val compose = createComposeRule()

    private val person = Friend("test", "Maya Chen", null, 0u)

    @Test
    fun olderReceiptsRetryInPlace() {
        val calls = mutableListOf<Pair<String, String?>>()
        val now = Instant.now()
        val first = FriendHistoryEntry("first", false, now, null)
        val older = FriendHistoryEntry("second", true, now.minusSeconds(300), now)
        var dismissed = false
        compose.setContent {
            WhispTheme(reduceMotion = true) {
                FriendHistoryScreen(
                    person, onDismiss = { dismissed = true },
                    load = { id, _, cursor ->
                        calls.add(id to cursor)
                        when (calls.size) {
                            1 -> CoreOutcome.Success(FriendHistoryPage(1u, 1u, listOf(first), "older"))
                            2 -> CoreOutcome.Failure(UiError.Offline)
                            else -> CoreOutcome.Success(FriendHistoryPage(1u, 1u, listOf(older), null))
                        }
                    },
                )
            }
        }
        compose.onNodeWithText("Show older whisps").performScrollTo().performClick()
        compose.onNodeWithText("Unopened", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Try again").performScrollTo().performClick()
        compose.onNodeWithText("Unopened", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Opened ", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Show older whisps").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.runOnIdle {
            assertTrue(dismissed)
            assertEquals(listOf("test" to null, "test" to "older", "test" to "older"), calls)
        }
    }

    @Test
    fun filtersUseCompleteHistoryWithoutReloading() {
        val now = Instant.now()
        val rows = listOf(FriendHistoryEntry("in", false, now, null), FriendHistoryEntry("out", true, now, now))
        val calls = mutableListOf<HistoryFilter>()
        compose.setContent {
            WhispTheme(reduceMotion = true) {
                FriendHistoryScreen(person, onDismiss = {}, load = { _, filter, _ ->
                    calls.add(filter)
                    CoreOutcome.Success(FriendHistoryPage(3u, 4u, rows, null))
                })
            }
        }
        compose.onNodeWithText("Unopened").assertIsDisplayed()
        compose.onNode(hasText("Sent") and hasClickAction()).performClick()
        compose.onNodeWithText("Unopened").assertDoesNotExist()
        compose.onNodeWithText("Opened ", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Received").performClick()
        compose.onNodeWithText("Opened ", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Unopened").assertIsDisplayed()
        compose.onNodeWithText("All").performClick().assertIsSelected()
        compose.onNodeWithText("3 sent · 4 received").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(HistoryFilter.ALL), calls) }
    }

    @Test
    fun filtersHaveIndependentCursors() {
        val now = Instant.now()
        val calls = mutableListOf<Pair<HistoryFilter, String?>>()
        compose.setContent {
            WhispTheme(reduceMotion = true) {
                FriendHistoryScreen(person, onDismiss = {}, load = { _, filter, cursor ->
                    calls.add(filter to cursor)
                    val rows = listOf(FriendHistoryEntry(cursor ?: "first", filter == HistoryFilter.SENT, now, null))
                    CoreOutcome.Success(FriendHistoryPage(3u, 4u, rows, if (cursor == null) filter.name else null))
                })
            }
        }
        compose.onNodeWithText("Sent").performClick()
        compose.onNodeWithText("Show older whisps").performScrollTo().performClick()
        compose.onNodeWithText("All").performClick()
        compose.onNodeWithText("Show older whisps").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(
                listOf(HistoryFilter.ALL to null, HistoryFilter.SENT to null, HistoryFilter.SENT to "SENT", HistoryFilter.ALL to "ALL"),
                calls,
            )
        }
    }

    @Test
    fun totalsRemainAfterReceiptsExpire() {
        compose.setContent {
            WhispTheme(reduceMotion = true) {
                FriendHistoryScreen(
                    person, onDismiss = {},
                    load = { _, _, _ -> CoreOutcome.Success(FriendHistoryPage(23u, 15u, emptyList(), null)) },
                )
            }
        }
        compose.onNodeWithText("23 sent · 15 received").assertIsDisplayed()
        compose.onNodeWithText("No whisps in the last 90 days").assertIsDisplayed()
    }
}
