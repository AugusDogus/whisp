package whisp.chat.feature.friends

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.hasText
import kotlinx.coroutines.CompletableDeferred
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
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
import whisp.chat.core.MediaKind
import whisp.chat.testing.FakeCore
import whisp.chat.core.CoreException
import whisp.chat.ui.theme.WhispTheme

internal fun testHistory(
    load: suspend (String, HistoryFilter, String?) -> FriendHistoryPage,
) = HistorySource(object : FakeCore() {
    override suspend fun friendHistory(friendId: String, filter: HistoryFilter, cursor: String?) =
        load(friendId, filter, cursor)
})

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class FriendHistoryTest {
    @get:Rule
    val compose = createComposeRule()

    private val person = Friend("test", "Maya Chen", null, 0u)

    @Test
    fun shortHistoryStartsBelowTheHeader() {
        val now = Instant.now()
        val row = FriendHistoryEntry("only", true, now, null)
        compose.setContent {
            WhispTheme {
                FriendHistoryContent(
                    person, FriendHistoryPage(1u, 0u, listOf(row), null), filter = HistoryFilter.ALL, onSelect = {},
                    loading = false, error = null, onNext = {}, onSend = {},
                )
            }
        }
        val list = compose.onNode(hasScrollToIndexAction()).getUnclippedBoundsInRoot()
        val summary = compose.onNodeWithText("Last 90 days").getUnclippedBoundsInRoot()
        val receipt = compose.onNodeWithText("Unopened").getUnclippedBoundsInRoot()
        assertTrue(summary.top - list.top in 0.dp..48.dp)
        assertTrue(receipt.top >= summary.bottom)
    }

    @Test
    fun threadOpensAtTheNewestReceipt() {
        val now = Instant.now()
        val rows = List(40) { i ->
            FriendHistoryEntry("entry-$i", i % 2 == 1, now.minusSeconds(60L * i), if (i == 0) null else now)
        }
        compose.setContent {
            WhispTheme(reduceMotion = true) {
                FriendHistoryScreen(person, source = testHistory { _, _, _ ->
                    FriendHistoryPage(20u, 20u, rows, null)
                })
            }
        }
        val latest = compose.onNode(hasText("Maya Chen") and hasText("Unopened")).assertIsDisplayed()
        val previous = compose.onAllNodes(hasText("Opened"))
        val newestY = latest.fetchSemanticsNode().boundsInRoot.top
        assertTrue(previous.fetchSemanticsNodes().any { it.boundsInRoot.bottom in 1f..newestY })
        compose.onNodeWithText("Last 90 days").assertDoesNotExist()
        val send = compose.onNodeWithText("Send whisp").getUnclippedBoundsInRoot()
        assertTrue(latest.getUnclippedBoundsInRoot().bottom < send.top)
        val list = compose.onNode(hasScrollToIndexAction())
        assertTrue(list.getUnclippedBoundsInRoot().bottom > send.bottom)
        list.performScrollToIndex(20)
        compose.onNodeWithText("20 sent · 20 received").assertIsDisplayed()
        compose.onNodeWithContentDescription("Show history filters").assertIsDisplayed()
        assertEquals(send, compose.onNodeWithText("Send whisp").getUnclippedBoundsInRoot())
    }

    @Test
    fun headerStaysInPlaceAcrossDaysAndAtBothEnds() {
        val today = LocalDate.of(2026, 12, 5)
        val now = today.atTime(0, 29).atZone(ZoneId.systemDefault()).toInstant()
        val rows = List(60) { i ->
            val sent = now.minusSeconds(i * 60L)
            FriendHistoryEntry("id-$i", i % 2 == 0, sent, sent)
        }
        compose.setContent {
            WhispTheme(reduceMotion = false) {
                FriendHistoryContent(
                    person, FriendHistoryPage(30u, 30u, rows, null), filter = HistoryFilter.ALL, onSelect = {},
                    loading = false, error = null, onNext = {}, today = today, onSend = {},
                )
            }
        }
        val list = compose.onNode(hasScrollToIndexAction())
        val totals = compose.onNodeWithText("30 sent · 30 received")
        val bounds = totals.assertIsDisplayed().getUnclippedBoundsInRoot()
        for (index in listOf(5, 30, 59, 0)) {
            list.performScrollToIndex(index)
            assertEquals(bounds, totals.assertIsDisplayed().getUnclippedBoundsInRoot())
        }
    }

    @Test
    fun consecutiveWhispsShareAHeadingAndOnlyTheTappedReceiptShowsTimes() {
        val now = Instant.parse("2026-12-05T12:01:00Z")
        val rows = listOf(
            FriendHistoryEntry("latest", true, now, null),
            FriendHistoryEntry("first", true, now.minusSeconds(60), now.minusSeconds(40)),
        )
        compose.setContent {
            WhispTheme(reduceMotion = true) {
                FriendHistoryScreen(person, source = testHistory { _, _, _ ->
                    FriendHistoryPage(2u, 0u, rows, null)
                })
            }
        }
        compose.onAllNodes(hasText("You"), useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodes(hasContentDescription("You, ", substring = true)).assertCountEquals(2)
        val details = compose.onNodeWithText("Sent ", substring = true)
        details.assertDoesNotExist()
        val receipt = compose.onNodeWithText("Opened")
        val sender = compose.onNodeWithText("You", useUnmergedTree = true)
        val bounds = receipt.getUnclippedBoundsInRoot()
        assertTrue(bounds.bottom - bounds.top >= 48.dp)
        val label = sender.getUnclippedBoundsInRoot()
        with(compose.density) {
            assertEquals(10.dp.roundToPx(), (label.left - bounds.left).roundToPx())
            assertEquals(8.dp.roundToPx(), (label.top - bounds.top).roundToPx())
        }
        receipt.performClick()
        details.assertIsDisplayed()
        val expanded = receipt.getUnclippedBoundsInRoot()
        assertEquals(label.left, sender.getUnclippedBoundsInRoot().left)
        with(compose.density) {
            assertEquals(8.dp.roundToPx(), (sender.getUnclippedBoundsInRoot().top - expanded.top).roundToPx())
        }
        compose.onNodeWithText(" · Opened ", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Unopened").performClick()
        details.assertIsDisplayed()
        compose.onNodeWithText(" · Opened ", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Unopened").performClick()
        details.assertDoesNotExist()
    }

    @Test
    fun pagingKeepsEachWhispTappableAndPreservesTheExpandedReceipt() {
        val now = LocalDate.now().atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant()
        val latest = FriendHistoryEntry("last", true, now, now, mediaKind = MediaKind.VIDEO)
        val first = FriendHistoryEntry("first", true, now.minusSeconds(90), now, mediaKind = MediaKind.PHOTO)
        compose.setContent {
            WhispTheme(reduceMotion = true) {
                FriendHistoryScreen(person, source = testHistory { _, _, cursor ->
                    if (cursor == null) FriendHistoryPage(2u, 0u, listOf(latest), "older")
                    else FriendHistoryPage(2u, 0u, listOf(first), null)
                })
            }
        }
        compose.onNodeWithText("Opened").performClick()
        compose.onNodeWithText("Show older whisps").performClick()
        compose.onAllNodes(hasText("Opened")).assertCountEquals(2)
        compose.onAllNodes(hasText("You"), useUnmergedTree = true).assertCountEquals(1)
        val photo = compose.onNodeWithText("Photo · Sent ", substring = true, useUnmergedTree = true)
        val video = compose.onNodeWithText("Video · Sent ", substring = true, useUnmergedTree = true)
        video.assertIsDisplayed()
        photo.assertDoesNotExist()
        compose.onNodeWithContentDescription("Photo, Opened", substring = true).performClick()
        photo.assertIsDisplayed()
        video.assertDoesNotExist()
    }

    @Test
    fun senderHeadingsRestartWhenTheDayOrSenderChanges() {
        val midnight = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant()
        fun receipt(minute: Int, sent: Boolean = true, opened: Boolean = true): FriendHistoryEntry {
            val date = midnight.plusSeconds(minute * 60L)
            return FriendHistoryEntry(minute.toString(), sent, date, if (opened) date else null)
        }
        val items = listOf(
            receipt(6), receipt(5), receipt(4, opened = false), receipt(3, opened = false),
            receipt(2, sent = false), receipt(1), receipt(0), receipt(-1),
        )
        compose.setContent {
            WhispTheme {
                FriendHistoryScreen(person, source = testHistory { _, _, _ ->
                    FriendHistoryPage(7u, 1u, items, null)
                })
            }
        }
        compose.onAllNodes(hasText("You"), useUnmergedTree = true).assertCountEquals(3)
        compose.onAllNodes(hasText("Unopened")).assertCountEquals(2)
        compose.onAllNodes(hasText("Opened")).assertCountEquals(6)
    }

    @Test
    fun verifiedTypesAreSpokenAndShownOnTapWhileUnknownStaysGeneric() {
        val now = Instant.now()
        val rows = listOf(
            FriendHistoryEntry("video", true, now, now, mediaKind = MediaKind.VIDEO),
            FriendHistoryEntry("photo", false, now.minusSeconds(60), null, mediaKind = MediaKind.PHOTO),
            FriendHistoryEntry("legacy", true, now.minusSeconds(120), null),
        )
        compose.setContent {
            WhispTheme(reduceMotion = true) {
                FriendHistoryScreen(person, source = testHistory { _, _, _ ->
                    FriendHistoryPage(2u, 1u, rows, null)
                })
            }
        }
        compose.onNodeWithContentDescription("Video, Opened", substring = true).performClick()
        compose.onNodeWithText("Video · Sent ", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Photo, Unopened", substring = true).performClick()
        compose.onNodeWithText("Photo · Sent ", substring = true).assertIsDisplayed()
        compose.onNode(hasText("You") and hasText("Unopened")).performClick()
        compose.onNodeWithText(" · Sent ", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Sent ", substring = true).assertIsDisplayed()
    }

    @Test
    fun olderReceiptsRetryInPlace() {
        val calls = mutableListOf<Pair<String, String?>>()
        val now = Instant.now()
        val first = FriendHistoryEntry("first", false, now, null)
        val older = FriendHistoryEntry("second", true, now.minusSeconds(48 * 3600L), now)
        compose.setContent {
            WhispTheme(reduceMotion = true) {
                FriendHistoryScreen(
                    person,
                    source = testHistory { id, _, cursor ->
                        calls.add(id to cursor)
                        when (calls.size) {
                            1 -> FriendHistoryPage(1u, 1u, listOf(first), "older")
                            2 -> throw CoreException.Network("offline")
                            else -> FriendHistoryPage(1u, 1u, listOf(older), null)
                        }
                    },
                )
            }
        }
        compose.onNodeWithText("Show older whisps").performScrollTo().performClick()
        compose.onNodeWithText("Unopened", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Try again").performScrollTo().performClick()
        compose.onNodeWithText("Unopened", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Opened").performScrollTo().assertIsDisplayed()
        val opened = compose.onNodeWithText("Opened").fetchSemanticsNode().boundsInRoot
        val unopened = compose.onNodeWithText("Unopened").fetchSemanticsNode().boundsInRoot
        assertTrue(opened.bottom <= unopened.top)
        val day = compose.onNodeWithText("Today,", substring = true).fetchSemanticsNode().boundsInRoot
        assertTrue(day.bottom <= unopened.top)
        compose.onNodeWithText("Show older whisps").assertDoesNotExist()
        compose.runOnIdle {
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
                FriendHistoryScreen(person, source = testHistory { _, filter, _ ->
                    calls.add(filter)
                    FriendHistoryPage(3u, 4u, rows, null)
                })
            }
        }
        compose.onNodeWithText("Unopened").assertIsDisplayed()
        compose.onNodeWithText("Sent").assertDoesNotExist()
        compose.onNodeWithContentDescription("Show history filters").performClick()
        compose.onNode(hasText("Sent") and hasClickAction()).performClick()
        compose.onNodeWithText("Unopened").assertDoesNotExist()
        compose.onNodeWithText("Opened").assertIsDisplayed()
        compose.onNodeWithText("Received").performClick()
        compose.onNodeWithText("Opened").assertDoesNotExist()
        compose.onNodeWithText("Unopened").assertIsDisplayed()
        compose.onNodeWithText("Received").assertIsSelected()
        compose.onNodeWithContentDescription("Hide history filters").performClick()
        compose.onNodeWithText("Received").assertDoesNotExist()
        compose.onNodeWithText("Opened").assertIsDisplayed()
        compose.onNodeWithText("Unopened").assertIsDisplayed()
        compose.onNodeWithText("3 sent · 4 received").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(HistoryFilter.ALL), calls) }
    }

    @Test
    fun filtersHaveIndependentCursors() {
        val now = Instant.now()
        val calls = mutableListOf<Pair<HistoryFilter, String?>>()
        compose.setContent {
            WhispTheme(reduceMotion = true) {
                FriendHistoryScreen(person, source = testHistory { _, filter, cursor ->
                    calls.add(filter to cursor)
                    val rows = listOf(FriendHistoryEntry(cursor ?: "first", filter == HistoryFilter.SENT, now, null))
                    FriendHistoryPage(3u, 4u, rows, if (cursor == null) filter.name else null)
                })
            }
        }
        compose.onNodeWithContentDescription("Show history filters").performClick()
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
    fun cachedReceiptsAppearBeforeRefreshAndMarkersResolveAfterStatus() {
        val now = Instant.now()
        val entry = FriendHistoryEntry("video", false, now, null)
        val cached = FriendHistoryPage(0u, 1u, listOf(entry), null)
        val network = CompletableDeferred<Unit>()
        val marker = CompletableDeferred<Unit>()
        val core = object : FakeCore() {
            override fun cachedFriendHistory(friendId: String) = cached
            override suspend fun refreshFriendHistory(friendId: String, filter: HistoryFilter, previous: FriendHistoryPage): FriendHistoryPage {
                network.await()
                return cached.copy(entries = listOf(entry.copy(openedAt = now, markerPending = true)))
            }
            override suspend fun historyMedia(friendId: String, page: FriendHistoryPage): FriendHistoryPage {
                marker.await()
                return page.copy(entries = listOf(entry.copy(openedAt = now, mediaKind = MediaKind.VIDEO)))
            }
        }
        compose.setContent { WhispTheme { FriendHistoryScreen(person, HistorySource(core)) } }
        compose.onNodeWithText("Unopened").assertIsDisplayed()
        network.complete(Unit)
        compose.onNodeWithText("Opened").assertIsDisplayed()
        marker.complete(Unit)
        compose.onNodeWithContentDescription("Video, Opened", substring = true).assertIsDisplayed()
    }

    /** 50 receipts from the cache, opened except `id-25`, then a refresh that puts an unopened one before them. */
    private fun refreshedHistory(network: CompletableDeferred<Unit>): HistorySource {
        val now = Instant.now()
        val rows = List(50) { i ->
            FriendHistoryEntry("id-$i", true, now.minusSeconds(60L * (i + 1)), if (i == 25) null else now)
        }
        val cached = FriendHistoryPage(50u, 0u, rows, null)
        return HistorySource(object : FakeCore() {
            override fun cachedFriendHistory(friendId: String) = cached
            override suspend fun refreshFriendHistory(friendId: String, filter: HistoryFilter, previous: FriendHistoryPage): FriendHistoryPage {
                network.await()
                return cached.copy(sent = 51u, entries = listOf(FriendHistoryEntry("new", true, now, null)) + rows)
            }
        })
    }

    @Test
    fun aNewReceiptAppearsAboveTheSendButtonWhenAtTheNewestEnd() {
        val network = CompletableDeferred<Unit>()
        val source = refreshedHistory(network)
        compose.setContent { WhispTheme(reduceMotion = true) { FriendHistoryScreen(person, source) } }
        compose.onNodeWithText("Unopened").assertDoesNotExist()
        network.complete(Unit)
        val latest = compose.onNodeWithText("Unopened").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(latest.bottom < compose.onNodeWithText("Send whisp").getUnclippedBoundsInRoot().top)
    }

    @Test
    fun aNewReceiptDoesNotMoveSomeoneReadingOlderHistory() {
        val network = CompletableDeferred<Unit>()
        val source = refreshedHistory(network)
        compose.setContent { WhispTheme(reduceMotion = true) { FriendHistoryScreen(person, source) } }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        // The only unopened receipt on screen: the new one would be a second match.
        val reading = compose.onNodeWithText("Unopened").assertIsDisplayed()
        val before = reading.getUnclippedBoundsInRoot()
        network.complete(Unit)
        compose.onNodeWithText("51 sent", substring = true).assertIsDisplayed()
        assertEquals(before, reading.getUnclippedBoundsInRoot())
    }

    @Test
    fun scrollingNearTheTopLoadsOlderReceiptsOnceAndKeepsTheAnchor() {
        val now = Instant.now()
        val calls = mutableListOf<String?>()
        val source = testHistory { _, _, cursor ->
            calls += cursor
            val start = if (cursor == null) 0 else 50
            val rows = List(50) { i ->
                val index = start + i
                FriendHistoryEntry("id-$index", index % 2 == 0, now.minusSeconds(index * 60L), if (index == 44) null else now)
            }
            FriendHistoryPage(50u, 50u, rows, if (cursor == null) "next" else null)
        }
        compose.setContent { WhispTheme { FriendHistoryScreen(person, source) } }
        compose.runOnIdle { assertEquals(listOf<String?>(null), calls) }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(41)
        compose.onNodeWithText("Unopened").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(null, "next"), calls) }
    }

    @Test
    fun totalsRemainAfterReceiptsExpire() {
        compose.setContent {
            WhispTheme(reduceMotion = true) {
                FriendHistoryScreen(
                    person,
                    source = testHistory { _, _, _ -> FriendHistoryPage(23u, 15u, emptyList(), null) },
                )
            }
        }
        compose.onNodeWithText("23 sent · 15 received").assertIsDisplayed()
        compose.onNodeWithText("No whisps in the last 90 days").assertIsDisplayed()
    }
}
