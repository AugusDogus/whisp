package whisp.chat.feature.camera.editor

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class SevenTVTest {
    private val id = "01F72M0M2800025C1Q6GVC52P0"

    @Test
    fun firstLaunchClaimSurvivesReopeningPreferences() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        fun prefs() = app.getSharedPreferences("prefetch-test", Context.MODE_PRIVATE)
        assertTrue(claimEmotePrefetch(prefs()))
        assertTrue(!claimEmotePrefetch(prefs()))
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
        assertEquals("Cat", result.emotes.single().name)
        assertEquals(
            listOf(3, 2, 1).map { "https://cdn.7tv.app/emote/$id/${it}x.gif" },
            result.emotes.single().renditions,
        )
        assertEquals("https://cdn.7tv.app/emote/$id/4x.webp", page(item()).emotes.single().renditions.single())
    }

    @Test
    fun selectsSmallPreviewsWithoutSacrificingExportResolution() {
        val images = """
            "images":[
              {"scale":4,"width":512,"height":512,"frameCount":1,"size":65000,"mime":"image/webp"},
              {"scale":2,"width":128,"height":128,"frameCount":1,"size":8000,"mime":"image/webp"}
            ]
        """.trimIndent()
        val emote = page("{$images," + item().drop(1)).emotes.single()
        assertEquals("2x.webp", emote.previewRenditions.first().substringAfterLast('/'))
        assertEquals("4x.webp", emote.renditions.first().substringAfterLast('/'))
    }

    @Test
    fun rejectsIneligibleEmotesAndUnsafePaths() {
        val result = page(
            item(listed = false), item(hidden = true), item(nsfw = true), item(deleted = true),
            item("../example.org"), item(id + "?"),
        )
        assertTrue(result.emotes.isEmpty())
    }

    @Test
    fun apiFailureIsNotAnEmptySearch() {
        assertThrows(JSONException::class.java) { SevenTV.decode("""{"data":null}""") }
        assertTrue(page().emotes.isEmpty())
    }
}
