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
 * text size and padding scale with the frame width, the band spans the width,
 * and [position] is its vertical center as a fraction of the frame height.
 */
object CaptionBand {
    /** Text size as a fraction of the frame width. */
    const val TEXT_SIZE = 0.048f

    /** Vertical padding above and below the text, as a multiple of the text size. */
    const val PADDING = 0.55f

    /** Horizontal text inset as a fraction of the frame width. */
    const val INSET = 0.05f

    /** Band color: black at 55%. */
    const val BAND_ALPHA = 0.55f

    /** Keeps the whole band inside the frame. */
    fun clampedCenter(position: Float, bandHeight: Float, frameHeight: Float): Float {
        val half = bandHeight / 2
        return (position * frameHeight).coerceIn(half, frameHeight - half)
    }

    /** Draws the band for [text] onto [canvas] of the given frame size. */
    fun draw(canvas: Canvas, width: Int, height: Int, text: String, position: Float) {
        val textSize = width * TEXT_SIZE
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            this.textSize = textSize
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val inset = (width * INSET).roundToInt()
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, (width - 2 * inset).coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .build()
        val bandHeight = layout.height + 2 * textSize * PADDING
        val center = clampedCenter(position, bandHeight, height.toFloat())
        val top = center - bandHeight / 2
        val band = Paint().apply { color = Color.argb((BAND_ALPHA * 255).roundToInt(), 0, 0, 0) }
        canvas.drawRect(0f, top, width.toFloat(), top + bandHeight, band)
        canvas.withTranslation(inset.toFloat(), top + textSize * PADDING) { layout.draw(this) }
    }

    /** A transparent frame-sized bitmap with only the band, for video overlays. */
    fun overlay(width: Int, height: Int, text: String, position: Float): Bitmap =
        createBitmap(width, height).also { bitmap ->
            draw(Canvas(bitmap), width, height, text, position)
        }
}
