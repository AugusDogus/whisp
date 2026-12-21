package whisp.chat.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import whisp.chat.core.MediaKind
import whisp.chat.ui.theme.WhispTheme

// Both silhouettes use the same 28-unit view box as the iOS receipts.
private val sentGlyph = PathParser().parsePathString(
    "M4.1 4.9 Q3.1 2.1 6 3.2 L24 12.65 Q26.5 14 24 15.35 L6 24.8 " +
        "Q3.1 25.9 4.1 23.1 L8.2 15.2 Q8.8 14 8.2 12.8 Z",
).toPath()
private val receivedGlyph = PathParser().parsePathString(
    "M14 2.1 Q15.95 2.1 17.75 3.9 L24.1 10.25 Q27.85 14 24.1 17.75 L17.75 24.1 " +
        "Q14 27.85 10.25 24.1 L3.9 17.75 Q0.15 14 3.9 10.25 L10.25 3.9 Q12.05 2.1 14 2.1 Z",
).toPath()
private val receiptOutline = Stroke(width = 2.85f, join = StrokeJoin.Round)

private val play = PathParser().parsePathString("M10.5 9 L19.5 14 L10.5 19 Z").toPath()
private val arrowPlay = PathParser().parsePathString("M11.6 10 L18.8 14 L11.6 18 Z").toPath()
private val videoArrow = Path().apply {
    fillType = PathFillType.EvenOdd
    addPath(sentGlyph)
    addPath(arrowPlay)
}
private val videoDiamond = Path().apply {
    fillType = PathFillType.EvenOdd
    addPath(receivedGlyph)
    addPath(play)
}

@Composable
internal fun SentGlyph(opened: Boolean, kind: MediaKind? = null) {
    val fill = when {
        kind == MediaKind.VIDEO -> if (opened) arrowPlay else videoArrow
        opened -> null
        else -> sentGlyph
    }
    ReceiptGlyph(sentGlyph, fill)
}

@Composable
internal fun ReceivedGlyph(unread: Boolean, kind: MediaKind? = null) {
    val fill = when {
        kind == MediaKind.VIDEO -> if (unread) videoDiamond else play
        unread -> receivedGlyph
        else -> null
    }
    ReceiptGlyph(receivedGlyph, fill)
}

@Composable
private fun ReceiptGlyph(outline: Path, fill: Path?) {
    val ink = WhispTheme.brand.signal
    Canvas(Modifier.size(18.dp)) {
        scale(size.minDimension / 28f, pivot = Offset.Zero) {
            if (fill != null) drawPath(fill, ink)
            drawPath(outline, ink, style = receiptOutline)
        }
    }
}
