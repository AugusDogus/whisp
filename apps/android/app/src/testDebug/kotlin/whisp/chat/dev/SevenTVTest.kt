package whisp.chat.dev

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.file.Files
import kotlin.time.measureTime

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class SevenTVTest {
    private val id = "01F72M0M2800025C1Q6GVC52P0"

    @Test
    fun firstLaunchClaimSurvivesReopeningPreferences() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        fun prefs() = app.getSharedPreferences("prefetch-test", Context.MODE_PRIVATE)
        assertTrue(claimStickerPrefetch(prefs()))
        assertTrue(!claimStickerPrefetch(prefs()))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun firstLaunchPrefetchFeedsThePicker() = runBlocking {
        assumeTrue(System.getenv("WHISP_BENCH_LIVE") == "1")
        val dir = Files.createTempDirectory("whisp-prefetch").toFile()
        SevenTV.setCacheDirectoryForTest(dir)
        SevenTV.clearMemoryCache()
        try {
            val background = measureTime { SevenTV.prefetchPopularPreviews() }
            val opened = System.nanoTime()
            val first = checkNotNull(SevenTV.cachedSearch("", 1)).stickers.take(16)
            val ready = first.mapNotNull(SevenTV::cachedPreview)
            val elapsed = System.nanoTime() - opened
            assertEquals(16, ready.size)
            assertTrue(first.all { SevenTV.cachedImage(it) == null })
            println("7TV first launch $background, 16 cached previews ${elapsed / 1_000_000.0} ms")
        } finally {
            SevenTV.clearMemoryCache()
            dir.deleteRecursively()
        }
    }

    private fun item(
        path: String = id,
        animated: Boolean = false,
        listed: Boolean = true,
        hidden: Boolean = false,
        nsfw: Boolean = false,
        deleted: Boolean = false,
    ) = """
        {"id":"$path","defaultName":"Cat","deleted":$deleted,
         "flags":{"animated":$animated,"publicListed":$listed,"private":$hidden,"nsfw":$nsfw}}
    """.trimIndent()

    private fun page(vararg items: String) = SevenTV.decode(
        """{"data":{"emotes":{"search":{"pageCount":3,"items":[${items.joinToString(",")}]}}}}""",
    )

    @Test
    fun preservesAnimationAndCollapsesDuplicates() {
        val result = page(item(animated = true), item())
        assertEquals(3, result.pageCount)
        assertEquals("Cat", result.stickers.single().name)
        assertEquals(
            listOf(3, 2, 1).map { "https://cdn.7tv.app/emote/$id/${it}x.gif" },
            result.stickers.single().renditions,
        )
        assertEquals("https://cdn.7tv.app/emote/$id/4x.webp", page(item()).stickers.single().renditions.single())
    }

    @Test
    fun selectsSmallPreviewsWithoutSacrificingExportResolution() {
        val images = """
            "images":[
              {"scale":4,"width":512,"height":512,"frameCount":1,"size":65000,"mime":"image/webp"},
              {"scale":2,"width":128,"height":128,"frameCount":1,"size":8000,"mime":"image/webp"}
            ]
        """.trimIndent()
        val sticker = page("{$images," + item().drop(1)).stickers.single()
        assertEquals("2x.webp", sticker.previewRenditions.first().substringAfterLast('/'))
        assertEquals("4x.webp", sticker.renditions.first().substringAfterLast('/'))
    }

    @Test
    fun rejectsIneligibleStickersAndUnsafePaths() {
        val result = page(
            item(listed = false), item(hidden = true), item(nsfw = true), item(deleted = true),
            item("../example.org"), item(id + "?"),
        )
        assertTrue(result.stickers.isEmpty())
    }

    @Test
    fun apiFailureIsNotAnEmptySearch() {
        assertThrows(JSONException::class.java) { SevenTV.decode("""{"data":null}""") }
        assertTrue(page().stickers.isEmpty())
    }
}
