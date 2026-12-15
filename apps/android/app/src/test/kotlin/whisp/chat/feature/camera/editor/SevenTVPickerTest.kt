package whisp.chat.feature.camera.editor

import android.app.Application
import androidx.compose.runtime.LaunchedEffect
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
        return "search:" + JSONObject(text).getJSONObject("variables").getString("query")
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

    private fun catalog() = """
        {"data":{"emotes":{"search":{"pageCount":1,"items":[${
        ids.joinToString(",") { id ->
            """{"id":"$id","defaultName":"Cat $id","deleted":false,
               "flags":{"animated":false,"publicListed":true,"private":false,"nsfw":false}}"""
        }
    }]}}}}
    """.trimIndent().encodeToByteArray()

    // Static, so no animation clock keeps Compose busy. Animated previews load the same way.
    private fun preview(id: String) = "https://cdn.7tv.app/emote/$id/2x.webp"

    private fun animatedPreview(id: String) = "https://cdn.7tv.app/emote/$id/1x.gif"

    private fun openPicker() {
        compose.setContent {
            val open = rememberEmotePicker(onPick = {})
            LaunchedEffect(Unit) { open() }
        }
        compose.waitUntil(10_000) { "search:" in transfers.started }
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
