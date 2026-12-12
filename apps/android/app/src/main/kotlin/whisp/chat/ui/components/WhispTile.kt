package whisp.chat.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import whisp.chat.core.MediaKind

/**
 * The received glyph in the status grammar (spec 3.1): a whisp is a small rounded
 * tile. Waiting, it is solid (ember, or violet with a play cut out for a video).
 * Seen, only a dashed trace of it is left in ash: it burned away. Never a plain
 * hollow square, which reads as an empty checkbox. Decorative.
 */
@Composable
fun WhispTile(kind: MediaKind?, seen: Boolean, tint: Color, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    Canvas(
        modifier
            .size(size)
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
    ) {
        val inset = 1.5.dp.toPx()
        val tile = Size(this.size.width - inset * 2, this.size.height - inset * 2)
        val corner = CornerRadius(tile.minDimension * 0.3f)
        val video = kind == MediaKind.VIDEO
        if (seen) {
            val stroke = 1.6.dp.toPx()
            drawRoundRect(
                color = tint,
                topLeft = Offset(inset, inset),
                size = tile,
                cornerRadius = corner,
                style = Stroke(
                    width = stroke,
                    cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.2.dp.toPx(), 2.6.dp.toPx())),
                ),
            )
            if (video) drawPlay(tint, Fill, scale = 0.32f)
        } else {
            drawRoundRect(color = tint, topLeft = Offset(inset, inset), size = tile, cornerRadius = corner)
            if (video) drawPlay(Color.Black, Fill, scale = 0.38f, blendMode = BlendMode.Clear)
        }
    }
}

/** A rounded play triangle centered in the tile, [scale] of its size. */
private fun DrawScope.drawPlay(color: Color, style: Fill, scale: Float, blendMode: BlendMode = BlendMode.SrcOver) {
    val h = size.minDimension * scale
    val w = h * 0.9f
    // Optically centered: a triangle's mass sits left of its box center.
    val left = center.x - w * 0.4f
    val top = center.y - h / 2
    val path = Path().apply {
        moveTo(left, top)
        lineTo(left + w, center.y)
        lineTo(left, top + h)
        close()
    }
    drawPath(path, color, style = style, blendMode = blendMode)
}
