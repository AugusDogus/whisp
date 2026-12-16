package whisp.chat.feature.camera.editor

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
import kotlin.math.roundToInt

@Composable
internal fun EmoteButton(onAdd: (Mark) -> Unit) {
    val openPicker = rememberEmotePicker { onAdd(BitmapEmote(it)) }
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

internal data class Anchor(val center: Offset = Offset(0.5f, 0.5f), val scale: Float = 1f) {
    fun scaledBy(factor: Float) = (scale * factor).coerceIn(0.3f, 4f)

    fun transformed(delta: Offset, factor: Float) = Anchor(
        Offset((center.x + delta.x).coerceIn(0f, 1f), (center.y + delta.y).coerceIn(0f, 1f)),
        scaledBy(factor),
    )

    fun bounds(size: Size, width: Float, height: Float): RectF {
        val left = (center.x * size.width - width / 2).coerceIn(0f, (size.width - width).coerceAtLeast(0f))
        val top = (center.y * size.height - height / 2).coerceIn(0f, (size.height - height).coerceAtLeast(0f))
        return RectF(left, top, left + width, top + height)
    }
}

/** 7TV bitmaps are shared with the picker. Positions are fractions of the review, never bitmap pixels. */
internal data class BitmapEmote(val emote: Emote, val anchor: Anchor = Anchor()) : Mark {
    override val durationMs get() = emote.durationMs

    private fun dimensions(size: Size, scale: Float): Size {
        val bitmap = emote.frame(0)
        val factor = size.minDimension * 0.24f * scale / maxOf(bitmap.width, bitmap.height)
        return Size(bitmap.width * factor, bitmap.height * factor)
    }

    // Keep a small grip on each edge, including after a pinch or a window resize.
    private fun visibleCenter(point: Offset, extent: Size, size: Size): Offset {
        fun overhang(length: Float) = length / 2 - minOf(length / 4, size.minDimension * 0.04f)
        val x = overhang(extent.width) / size.width
        val y = overhang(extent.height) / size.height
        return Offset(point.x.coerceIn(-x, 1f + x), point.y.coerceIn(-y, 1f + y))
    }

    fun moved(delta: Offset, factor: Float, size: Size): Anchor {
        val scale = anchor.scaledBy(factor)
        val start = visibleCenter(anchor.center, dimensions(size, anchor.scale), size)
        return Anchor(visibleCenter(start + delta, dimensions(size, scale), size), scale)
    }

    override fun prepare(size: Size): PreparedMark {
        val bitmap = emote.frame(0)
        val extent = dimensions(size, anchor.scale)
        val center = visibleCenter(anchor.center, extent, size)
        val x = center.x * size.width
        val y = center.y * size.height
        val bounds = RectF(x - extent.width / 2, y - extent.height / 2, x + extent.width / 2, y + extent.height / 2)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        return PreparedMark(
            draw = { it.drawBitmap(bitmap, null, bounds, paint) },
            drawAt = { canvas, time -> canvas.drawBitmap(emote.frame(time), null, bounds, paint) },
            touches = { bounds.contains(it.x, it.y) },
            bounds = RectF(bounds).apply { inset(-1f, -1f) },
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
        val fit = minOf(1f, size.height * 0.94f / layout.height.coerceAtLeast(1))
        val bounds = anchor.bounds(size, layout.width * fit, layout.height * fit)
        return PreparedMark(
            draw = { canvas ->
                canvas.withTranslation(bounds.left, bounds.top) {
                    scale(fit, fit)
                    layout.draw(this)
                }
            },
            touches = { bounds.contains(it.x, it.y) },
            // The text shadow reaches past the layout.
            bounds = RectF(bounds).apply { inset(-paint.textSize * 0.25f, -paint.textSize * 0.25f) },
        )
    }
}
