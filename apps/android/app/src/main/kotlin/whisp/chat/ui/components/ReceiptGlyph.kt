package whisp.chat.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import whisp.chat.core.MediaKind
import whisp.chat.ui.theme.WhispContrast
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

// Only the receipt and its unread label encode media. Rings and counts can cover a mixed queue.
@Composable
internal fun receiptInk(kind: MediaKind?): Color {
    if (kind == null) return WhispTheme.signalInk
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val increased = WhispTheme.contrast != WhispContrast.Standard
    val photo = kind == MediaKind.PHOTO
    return when {
        dark && increased -> if (photo) Color(0xFFFFA0B3) else Color(0xFFD0A3FF)
        dark -> if (photo) Color(0xFFFF617C) else Color(0xFFC17AFF)
        increased -> if (photo) Color(0xFFA00938) else Color(0xFF6F189C)
        else -> if (photo) Color(0xFFD11347) else Color(0xFF8D27D0)
    }
}

@Composable
internal fun ReceiptGlyph(kind: MediaKind? = null, sentByMe: Boolean, opened: Boolean) {
    val outline = if (sentByMe) sentGlyph else receivedGlyph
    val ink = if (kind == null) WhispTheme.brand.signal else receiptInk(kind)
    Canvas(Modifier.size(18.dp)) {
        scale(size.minDimension / 28f, pivot = Offset.Zero) {
            if (!opened) drawPath(outline, ink)
            drawPath(outline, ink, style = receiptOutline)
        }
    }
}
