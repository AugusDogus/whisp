package whisp.chat.feature.camera.editor

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Holds every 7TV transfer until the test answers it, and records the ones abandoned. */
private class HeldTransfers {
    val started = CopyOnWriteArrayList<String>()
    val cancelled = CopyOnWriteArrayList<String>()
    private val answers = ConcurrentHashMap<String, CompletableDeferred<ByteArray>>()

    fun answer(key: String, bytes: ByteArray) {
        answers.computeIfAbsent(key) { CompletableDeferred() }.complete(bytes)
    }

    suspend fun transfer(request: Request, @Suppress("UNUSED_PARAMETER") limit: Int): ByteArray {
        val key = key(request)
        started += key
        try {
            return answers.computeIfAbsent(key) { CompletableDeferred() }.await()
        } catch (cancelled: CancellationException) {
            this.cancelled += key
            throw cancelled
        }
    }

    /** `search:<query>` for catalog searches, otherwise the emote URL. */
    private fun key(request: Request): String {
        val body = request.body ?: return request.url.toString()
        val text = Buffer().also(body::writeTo).readUtf8()
        val variables = JSONObject(text).getJSONObject("variables")
        val page = variables.getInt("page")
        return "search:" + variables.getString("query") + if (page == 1) "" else ":$page"
    }
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class SevenTVPickerTest {
    @get:Rule
    val compose = createComposeRule()

    private val transfers = HeldTransfers()
    private val original = SevenTV.transfer
    private val ids = listOf("A", "B", "C").map { "01F72M0M2800025C1Q6GVC52P$it" }

    @Before
    fun holdTransfers() {
        SevenTV.setCacheDirectoryForTest(Files.createTempDirectory("whisp-seven-tv").toFile())
        SevenTV.clearAllCaches()
        SevenTV.transfer = transfers::transfer
    }

    @After
    fun restoreTransfers() {
        SevenTV.transfer = original
        SevenTV.clearAllCaches()
    }

    private fun catalog(pageCount: Int = 1) = """
        {"data":{"emotes":{"search":{"pageCount":$pageCount,"items":[${
        ids.joinToString(",") { id ->
            """{"id":"$id","defaultName":"Cat $id","deleted":false,
               "flags":{"animated":false,"publicListed":true,"private":false,"nsfw":false}}"""
        }
    }]}}}}
    """.trimIndent().encodeToByteArray()

    // Static, so no animation clock keeps Compose busy. Animated previews load the same way.
    private fun preview(id: String) = "https://cdn.7tv.app/emote/$id/2x.webp"

    private fun animatedPreview(id: String) = "https://cdn.7tv.app/emote/$id/1x.gif"

    private fun openPicker(onPick: (BitmapEmote) -> Unit = {}) {
        compose.setContent {
            val open = rememberEmotePicker(onPick)
            LaunchedEffect(Unit) { open() }
        }
        compose.waitUntil(10_000) { "search:" in transfers.started }
    }

    @Test
    fun incompleteRowsCarryForwardUntilTheLastPage() {
        assertEquals(30, gridCount(32, 5, hasMore = true))
        assertEquals(60, gridCount(64, 5, hasMore = true))
        assertEquals(64, gridCount(64, 5, hasMore = false))
        assertEquals(63, gridCount(64, 9, hasMore = true))
    }

    @Test
    fun tapPlacesPreviewBeforeFullTransferAndUpgradeKeepsEdits() {
        fun pixels(size: Int) = ByteArrayOutputStream().also {
            Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        var picked: BitmapEmote? = null
        openPicker { picked = it }
        val id = ids.first()
        val item = SevenTV.CatalogEmote(id, "Cat $id", false)
        transfers.answer("search:", catalog())
        transfers.answer(preview(id), pixels(16))
        compose.waitUntil(5_000) { SevenTV.cachedPreview(item) != null }
        compose.onNodeWithText("Cat $id").performClick()
        val placed = compose.runOnIdle { requireNotNull(picked) }
        compose.onNodeWithText("Search 7TV").assertDoesNotExist()
        assertEquals(16, placed.emote.frame(0).width)
        val full = item.renditions.first()
        assertTrue(full !in transfers.started)
        runBlocking {
            withTimeout(5_000) {
                val load = async { placed.upgrade?.resolve() }
                while (full !in transfers.started) yield()
                val moved = placed.copy(anchor = Anchor(Offset(0.2f, 0.3f), 2f))
                val exporting = async(start = CoroutineStart.UNDISPATCHED) { moved.forExport() }
                transfers.answer(full, pixels(64))
                val exported = exporting.await()
                assertEquals(moved.anchor, exported.anchor)
                assertEquals(64, exported.emote.frame(0).width)
                assertEquals(load.await(), exported.emote)
                assertEquals(1, transfers.started.count { it == full })
            }
        }
    }

    @Test
    fun shortAndDuplicatePagesKeepLoadingUntilTheGridFillsOrResultsEnd() {
        openPicker()
        transfers.answer("search:", catalog(3))
        compose.waitUntil(5_000) { "search::2" in transfers.started }
        transfers.answer("search::2", catalog(3))
        compose.waitUntil(5_000) { "search::3" in transfers.started }
        transfers.answer("search::3", catalog(3))
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Cat ${ids.first()}").fetchSemanticsNodes().size == 1 }
        compose.runOnIdle { assertEquals(3, transfers.started.count { it.startsWith("search:") }) }
    }

    @Test
    fun closingThePickerCancelsTheSearchStartedOnTheTap() {
        openPicker()
        compose.onNodeWithContentDescription("Cancel").performClick()
        compose.waitUntil(10_000) { "search:" in transfers.cancelled }
    }

    @Test
    fun changingTheQueryAbandonsThePopularPreviews() {
        openPicker()
        transfers.answer("search:", catalog())
        compose.waitUntil(10_000) { ids.all { preview(it) in transfers.started } }
        compose.onNodeWithText("Search 7TV").performTextInput("cat")
        compose.waitUntil(10_000) { ids.all { preview(it) in transfers.cancelled } }
        compose.waitUntil(10_000) { "search:cat" in transfers.started }
    }

    @Test
    fun anOpeningAbandonedByTheQueryLoadsAgainWhenTheQueryClears() {
        openPicker()
        compose.onNodeWithText("Search 7TV").performTextInput("cat")
        compose.waitUntil(10_000) { "search:" in transfers.cancelled }
        compose.onNodeWithText("cat").performTextClearance()
        compose.waitUntil(10_000) { transfers.started.count { it == "search:" } == 2 }
        transfers.answer("search:", catalog())
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Cat ${ids.first()}").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun aStaleCatalogShowsAtOnceAndRevalidatesOnceAfterItsCallersLeave() = runBlocking {
        val dir = Files.createTempDirectory("whisp-seven-tv").toFile()
        SevenTV.setCacheDirectoryForTest(dir)
        val file = java.io.File(dir, "catalog_top_p1.json")
        file.writeBytes(catalog())
        file.setLastModified(System.currentTimeMillis() - 60 * 60 * 1000L)
        assertEquals(ids.size, SevenTV.search("", 1)?.emotes?.size)
        // A second stale read (memory evicted) while the first revalidation still runs.
        SevenTV.clearMemoryCache()
        assertEquals(ids.size, SevenTV.search("", 1)?.emotes?.size)
        withTimeout(10_000) { while ("search:" !in transfers.started) yield() }
        Thread.sleep(100)
        assertEquals("concurrent stale reads share one revalidation", listOf("search:"), transfers.started.toList())
        SevenTV.clearMemoryCache()
        transfers.answer("search:", catalog())
        withTimeout(10_000) { while (SevenTV.cachedSearch("", 1) == null) yield() }
        assertTrue(transfers.cancelled.isEmpty())
    }

    @Test
    fun aTileStillWaitingKeepsThePreviewAnAbandonedPrefetchShared() = runBlocking {
        val emote = SevenTV.CatalogEmote(ids.first(), "Cat", animated = true)
        val prefetch = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            SevenTV.prefetchPreviews(listOf(emote))
        }
        val tile = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { SevenTV.preview(emote) }
        while (animatedPreview(emote.id) !in transfers.started) yield()
        prefetch.cancelAndJoin()
        transfers.answer(animatedPreview(emote.id), syntheticGif(width = 32, height = 32, frames = 4))
        assertNotNull(withTimeout(10_000) { tile.await() })
        assertEquals(listOf(animatedPreview(emote.id)), transfers.started.toList())
        assertTrue(transfers.cancelled.isEmpty())
    }

    @Test
    fun anAbandonedPrefetchWithNoOtherWaiterCancelsItsTransfer() = runBlocking {
        val emote = SevenTV.CatalogEmote(ids.first(), "Cat", animated = true)
        val prefetch = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            SevenTV.prefetchPreviews(listOf(emote))
        }
        while (animatedPreview(emote.id) !in transfers.started) yield()
        prefetch.cancelAndJoin()
        withTimeout(10_000) { while (animatedPreview(emote.id) !in transfers.cancelled) yield() }
    }
}
