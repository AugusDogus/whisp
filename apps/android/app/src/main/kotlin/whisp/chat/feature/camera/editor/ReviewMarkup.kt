package whisp.chat.feature.camera.editor

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddReaction
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FormatBold
import androidx.compose.material.icons.rounded.Title
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.withRotation
import androidx.core.graphics.withTranslation
import whisp.chat.R
import whisp.chat.feature.camera.Caption
import whisp.chat.feature.camera.CaptionActions
import whisp.chat.feature.camera.CaptionStyle
import whisp.chat.feature.camera.EditorArc
import whisp.chat.feature.camera.InkColors
import whisp.chat.feature.camera.LocalReviewLayout
import whisp.chat.feature.camera.ReviewLayout
import whisp.chat.feature.camera.ToolButton
import whisp.chat.feature.camera.Mark
import whisp.chat.feature.camera.PreparedMark
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
internal fun EmoteButton(onAdd: (Mark) -> Unit) {
    val openPicker = rememberEmotePicker(onAdd)
    IconButton(onClick = openPicker, shapes = IconButtonDefaults.shapes()) {
        Icon(Icons.Rounded.AddReaction, stringResource(R.string.markup_emotes))
    }
}

internal enum class Lettering(val label: Int, val family: FontFamily, val typeface: Typeface) {
    Bold(R.string.markup_bold, FontFamily.SansSerif, Typeface.DEFAULT_BOLD),
    Serif(R.string.markup_serif, FontFamily.Serif, Typeface.SERIF),
    Mono(R.string.markup_mono, FontFamily.Monospace, Typeface.MONOSPACE),
}

@Composable
internal fun DeleteText(id: Int, actions: CaptionActions, modifier: Modifier) {
    FilledTonalIconButton(onClick = { actions.onText(id, ""); actions.onDone() }, modifier = modifier) {
        Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.markup_delete_text))
    }
}

/** Text always starts in the inline caption field. Changing style keeps its focus and contents. */
@Composable
internal fun TextStyles(caption: Caption, actions: CaptionActions) {
    val custom = caption.style as? LetterStyle
    var lastStyle by remember(caption.id) { mutableStateOf(LetterStyle(anchor = Anchor(Offset(0.5f, caption.position)))) }
    var colors by remember(caption.id) { mutableStateOf(false) }
    BoxWithConstraints(
        Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).padding(horizontal = 8.dp),
    ) {
        val arc = LocalReviewLayout.current == ReviewLayout.Arc && maxWidth < 588.dp
        val motion = if (arc) arcKeyboardMotion() else ArcKeyboardMotion(0f, 0.dp)
        Column(Modifier.padding(bottom = motion.extraLift), horizontalAlignment = Alignment.CenterHorizontally) {
            if (colors) {
                Surface(
                    modifier = Modifier.padding(bottom = 8.dp),
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    InkColors(custom?.color ?: Color.White) { color ->
                        actions.onStyle(caption.id, (custom ?: lastStyle).copy(color = color))
                        colors = false
                    }
                }
            }
            EditorArc(motion.bend, stringResource(R.string.caption_done), actions.onDone) {
                ToolButton(custom == null, {
                    if (custom != null) lastStyle = custom
                    actions.onStyle(caption.id, null)
                    colors = false
                }) { Icon(Icons.Rounded.ClosedCaption, stringResource(R.string.markup_band)) }
                Lettering.entries.forEach { option ->
                    ToolButton(option == custom?.face, {
                        actions.onStyle(caption.id, (custom ?: lastStyle).copy(face = option))
                        colors = false
                    }) {
                        val icon = when (option) {
                            Lettering.Bold -> Icons.Rounded.FormatBold
                            Lettering.Serif -> Icons.Rounded.Title
                            Lettering.Mono -> Icons.Rounded.Code
                        }
                        Icon(icon, stringResource(option.label))
                    }
                }
                ToolButton(colors, { colors = !colors }) {
                    val label = stringResource(R.string.markup_text_color)
                    Box(
                        Modifier.size(24.dp).background(custom?.color ?: Color.White, CircleShape)
                            .border(1.dp, LocalContentColor.current.copy(alpha = 0.65f), CircleShape)
                            .semantics { contentDescription = label },
                    )
                }
            }
        }
    }
}

internal data class Anchor(val center: Offset = Offset(0.5f, 0.5f), val scale: Float = 1f, val degrees: Float = 0f) {
    fun scaledBy(factor: Float) = (scale * factor).coerceIn(0.3f, 4f)

    fun transformed(delta: Offset, factor: Float, rotation: Float = 0f) = Anchor(
        Offset((center.x + delta.x).coerceIn(0f, 1f), (center.y + delta.y).coerceIn(0f, 1f)),
        scaledBy(factor),
        (degrees + rotation) % 360f,
    )

    fun bounds(size: Size, width: Float, height: Float): RectF {
        val left = (center.x * size.width - width / 2).coerceIn(0f, (size.width - width).coerceAtLeast(0f))
        val top = (center.y * size.height - height / 2).coerceIn(0f, (size.height - height).coerceAtLeast(0f))
        return RectF(left, top, left + width, top + height)
    }
}

private fun Offset.inLocalAxes(degrees: Float): Offset {
    if (degrees == 0f) return this
    val radians = Math.toRadians(degrees.toDouble())
    val c = cos(radians).toFloat()
    val s = sin(radians).toFloat()
    return Offset(x * c + y * s, y * c - x * s)
}

/** 7TV bitmaps are shared with the picker. Positions are fractions of the review, never bitmap pixels. */
internal data class BitmapEmote(
    val emote: Emote,
    val anchor: Anchor = Anchor(),
    val upgrade: EmoteUpgrade? = null,
) : Mark {
    private val current get() = upgrade?.resolved ?: emote
    override val durationMs get() = current.durationMs
    val animated get() = upgrade?.item?.animated ?: emote.animated

    suspend fun forExport(): BitmapEmote {
        val source = upgrade ?: return this
        val complete = source.resolve() ?: throw java.io.IOException("Could not load the emote animation")
        return copy(emote = complete, upgrade = null)
    }

    private fun dimensions(size: Size, scale: Float): Size {
        val bitmap = emote.frame(0)
        val factor = size.minDimension * 0.24f * scale / maxOf(bitmap.width, bitmap.height)
        return Size(bitmap.width * factor, bitmap.height * factor)
    }

    // Keep the nearest canvas point inside the actual rotated emote, even at a corner.
    private fun Anchor.visibleCenter(size: Size, extent: Size = dimensions(size, scale)): Offset {
        val edge = Offset(center.x.coerceIn(0f, 1f), center.y.coerceIn(0f, 1f))
        if (edge == center) return center
        val outside = center - edge
        val local = Offset(outside.x * size.width, outside.y * size.height).inLocalAxes(degrees)
        fun overhang(length: Float) = length / 2 - minOf(length / 4, size.minDimension * 0.04f)
        val excess = maxOf(1f, abs(local.x) / overhang(extent.width), abs(local.y) / overhang(extent.height))
        return edge + outside / excess
    }

    fun moved(delta: Offset, factor: Float, size: Size, rotation: Float = 0f): Anchor {
        val next = Anchor(anchor.visibleCenter(size) + delta, anchor.scaledBy(factor), (anchor.degrees + rotation) % 360f)
        return next.copy(center = next.visibleCenter(size))
    }

    override fun prepare(size: Size): PreparedMark {
        val extent = dimensions(size, anchor.scale)
        val center = anchor.visibleCenter(size, extent)
        val x = center.x * size.width
        val y = center.y * size.height
        val bounds = RectF(x - extent.width / 2, y - extent.height / 2, x + extent.width / 2, y + extent.height / 2)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val angle = anchor.degrees
        val coverage = RectF(bounds)
        if (angle != 0f) Matrix().apply { setRotate(angle, x, y) }.mapRect(coverage)
        fun draw(canvas: Canvas, time: Long) {
            val bitmap = current.frame(time)
            if (angle == 0f) canvas.drawBitmap(bitmap, null, bounds, paint)
            else canvas.withRotation(angle, x, y) { drawBitmap(bitmap, null, bounds, paint) }
        }
        return PreparedMark(
            draw = { draw(it, 0) },
            drawAt = ::draw,
            touches = {
                val local = (it - Offset(x, y)).inLocalAxes(angle)
                abs(local.x) <= extent.width / 2 && abs(local.y) <= extent.height / 2
            },
            bounds = coverage.apply { inset(-1f, -1f) },
        )
    }
}

internal data class LetterStyle(
    val face: Lettering = Lettering.Bold,
    val color: Color = Color.White,
    val anchor: Anchor = Anchor(),
) : CaptionStyle {
    override val position get() = anchor.center.y

    override val editorStyle get() = TextStyle(
        color = color,
        fontFamily = face.family,
        fontWeight = if (face == Lettering.Bold) FontWeight.Bold else FontWeight.Normal,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        fontSize = 22.sp,
    )

    override fun prepare(text: String, size: Size): PreparedMark {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = this@LetterStyle.color.toArgb()
            typeface = face.typeface
            textSize = size.minDimension * 0.085f * anchor.scale
            setShadowLayer(textSize * 0.08f, 0f, textSize * 0.03f, android.graphics.Color.BLACK)
        }
        val wrapWidth = minOf(size.width * 0.92f, paint.measureText(text) + 2f).roundToInt().coerceAtLeast(1)
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, wrapWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .build()
        // Fit the rotated layout to the canvas without changing its line breaks.
        val angle = anchor.degrees
        val coverage = RectF(0f, 0f, layout.width.toFloat(), layout.height.toFloat())
        if (angle != 0f) Matrix().apply { setRotate(angle) }.mapRect(coverage)
        val fit = minOf(1f, size.width / coverage.width(), size.height * 0.94f / coverage.height())
        val bounds = anchor.bounds(size, coverage.width() * fit, coverage.height() * fit)
        val center = Offset(bounds.centerX(), bounds.centerY())
        return PreparedMark(
            draw = { canvas ->
                canvas.withTranslation(center.x, center.y) {
                    rotate(angle)
                    scale(fit, fit)
                    translate(-layout.width / 2f, -layout.height / 2f)
                    layout.draw(this)
                }
            },
            touches = {
                val local = (it - center).inLocalAxes(angle)
                abs(local.x) <= layout.width * fit / 2 && abs(local.y) <= layout.height * fit / 2
            },
            // The text shadow reaches past the layout.
            bounds = RectF(bounds).apply { inset(-paint.textSize * 0.25f, -paint.textSize * 0.25f) },
        )
    }
}
