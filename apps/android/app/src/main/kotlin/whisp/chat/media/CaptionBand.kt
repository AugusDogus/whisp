package whisp.chat.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import kotlin.math.roundToInt

/**
 * The caption band's geometry, shared by the on-screen editor and the renderers
 * that burn it into photos and videos, so what is previewed is what is sent:
 * text size and padding scale with the visible width, the band spans the frame,
 * and [position] is its vertical center as a fraction of the visible height.
 *
 * "Visible" is the part of the frame a full-screen `ContentScale.Crop` viewport
 * shows (review and viewer both crop), so text never runs into cropped-off edges.
 */
object CaptionBand {
    // The Expo caption editor's look (and iOS's): regular 18dp text with 6dp above
    // and below and 12dp at the sides, on 60% black, on a 411dp-wide phone.

    /** Text size as a fraction of the frame width. */
    const val TEXT_SIZE = 18f / 411f

    /** Vertical padding above and below the text, as a multiple of the text size. */
    const val PADDING = 6f / 18f

    /** Horizontal text inset as a fraction of the frame width. */
    const val INSET = 12f / 411f

    /** Band color: black at 60%. */
    const val BAND_ALPHA = 0.6f

    /** Keeps the whole band inside the frame. */
    fun clampedCenter(position: Float, bandHeight: Float, frameHeight: Float): Float {
        val half = bandHeight / 2
        return (position * frameHeight).coerceIn(half, frameHeight - half)
    }

    /** The region of a frame a viewport shows, in frame pixels. */
    data class Visible(val left: Float, val top: Float, val width: Float, val height: Float)

    /**
     * What a viewport of [viewportAspect] (width / height) shows of a [width] x
     * [height] frame scaled to fill it; the whole frame when the viewport is unknown.
     */
    fun visible(width: Int, height: Int, viewportAspect: Float?): Visible {
        val w = width.toFloat()
        val h = height.toFloat()
        return when {
            viewportAspect == null || viewportAspect <= 0f -> Visible(0f, 0f, w, h)
            w / h > viewportAspect -> (h * viewportAspect).let { Visible((w - it) / 2, 0f, it, h) }
            else -> (w / viewportAspect).let { Visible(0f, (h - it) / 2, w, it) }
        }
    }

    /**
     * Draws the band for [text] onto [canvas] of the given frame size, laid out for
     * a viewport of [viewportAspect] (see [visible]).
     */
    fun draw(canvas: Canvas, width: Int, height: Int, text: String, position: Float, viewportAspect: Float?) {
        val visible = visible(width, height, viewportAspect)
        val textSize = visible.width * TEXT_SIZE
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            this.textSize = textSize
            typeface = Typeface.DEFAULT
        }
        val inset = visible.width * INSET
        val wrapWidth = (visible.width - 2 * inset).roundToInt().coerceAtLeast(1)
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, wrapWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .build()
        val bandHeight = layout.height + 2 * textSize * PADDING
        val center = visible.top + clampedCenter(position, bandHeight, visible.height)
        val top = center - bandHeight / 2
        val band = Paint().apply { color = Color.argb((BAND_ALPHA * 255).roundToInt(), 0, 0, 0) }
        canvas.drawRect(0f, top, width.toFloat(), top + bandHeight, band)
        canvas.withTranslation(visible.left + inset, top + textSize * PADDING) { layout.draw(this) }
    }

    /** One band to burn: its text and vertical center (see [draw]). */
    data class Band(val text: String, val position: Float)

    /** Draws every band, in order, as [draw] does. */
    fun drawAll(canvas: Canvas, width: Int, height: Int, bands: List<Band>, viewportAspect: Float?) =
        bands.forEach { draw(canvas, width, height, it.text, it.position, viewportAspect) }

    /** A transparent frame-sized bitmap with only the bands, for video overlays. */
    fun overlay(width: Int, height: Int, bands: List<Band>, viewportAspect: Float?): Bitmap =
        createBitmap(width, height).also { bitmap ->
            drawAll(Canvas(bitmap), width, height, bands, viewportAspect)
        }
}
