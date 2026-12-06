package whisp.chat.media

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class CaptionBandTest {
    @Test
    fun `a portrait photo on a tall screen shows only its middle columns`() {
        // 3:4 photo, 9:20 viewport, ContentScale.Crop: full height, 60% of the width.
        assertEquals(
            CaptionBand.Visible(left = 600f, top = 0f, width = 1800f, height = 4000f),
            CaptionBand.visible(width = 3000, height = 4000, viewportAspect = 9f / 20f),
        )
    }

    @Test
    fun `a frame wider than tall viewport crops its top and bottom instead`() {
        assertEquals(
            CaptionBand.Visible(left = 0f, top = 250f, width = 1000f, height = 1500f),
            CaptionBand.visible(width = 1000, height = 2000, viewportAspect = 2f / 3f),
        )
    }

    @Test
    fun `without a known viewport the whole frame is visible`() {
        assertEquals(
            CaptionBand.Visible(left = 0f, top = 0f, width = 300f, height = 400f),
            CaptionBand.visible(width = 300, height = 400, viewportAspect = null),
        )
    }

    @Test
    fun `a long caption stays inside the part of a portrait photo the viewer shows`() {
        val bitmap = Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
        val caption = "a long caption that wraps across the whole band and would run off both edges"

        CaptionBand.draw(Canvas(bitmap), 300, 400, caption, position = 0.5f, viewportAspect = 9f / 20f)

        // Visible columns are 60..240; nothing bright may be drawn outside them.
        val hidden = (0 until 400).flatMap { y -> (0 until 60).map { x -> bitmap.getPixel(x, y) } + (240 until 300).map { x -> bitmap.getPixel(x, y) } }
        assertTrue(hidden.none { Color.red(it) > 128 })
        val shown = (0 until 400).flatMap { y -> (60 until 240).map { x -> bitmap.getPixel(x, y) } }
        assertTrue(shown.any { Color.red(it) > 128 })
    }
}
