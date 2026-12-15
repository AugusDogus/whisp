package whisp.chat.feature.camera

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.dp
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin

/** Review and its editors share the same five slots. The keyboard compresses
 * the centerline vertically, leaving button size and stroke thickness alone. */
internal class ToolArc(open: Float = 1f, private val bend: Float = 1f) {
    private val radius = 36f + 144f * open
    private val crown = 34f - 6f * open
    private val cap = 16f + 12f * open
    val height = (56 + 36 * bend).dp

    fun position(slot: Int): Offset {
        if (slot in 0..4) {
            return Offset(radius * slotSin[slot], crown + radius * slotOneMinusCos[slot] * bend)
        }
        val angle = (slot - 2) * halfSweep / 2
        return Offset(radius * sin(angle), crown + radius * (1 - cos(angle)) * bend)
    }

    fun draw(scope: DrawScope, color: Color) = draw(scope, (radius - 36f) / 144f, bend, color)

    companion object {
        val width = 272.dp
        val inset = 50.dp // From the bottom of the round Send button.
        val sendPadding = 44.dp
        private val halfSweep = asin(0.6f)
        private val sweepDegrees = Math.toDegrees(halfSweep.toDouble()).toFloat()
        private val slotSin = FloatArray(5) { slot -> sin((slot - 2) * halfSweep / 2) }
        private val slotOneMinusCos = FloatArray(5) { slot -> 1f - cos((slot - 2) * halfSweep / 2) }

        /** Allocation-free slot position for animation frames. */
        fun slotX(open: Float, slot: Int): Float = (36f + 144f * open) * slotSin[slot]

        fun slotY(open: Float, bend: Float, slot: Int): Float =
            (34f - 6f * open) + (36f + 144f * open) * slotOneMinusCos[slot] * bend

        fun draw(scope: DrawScope, open: Float, bend: Float, color: Color) = with(scope) {
            val radius = 36f + 144f * open
            val crown = 34f - 6f * open
            val cap = 16f + 12f * open
            val r = radius.dp.toPx()
            val y = crown.dp.toPx()
            val stroke = 2 * cap.dp.toPx()
            if (bend == 0f) {
                drawLine(color, Offset(center.x - r * 0.6f, y), Offset(center.x + r * 0.6f, y), stroke, StrokeCap.Round)
            } else {
                drawArc(
                    color, -90f - sweepDegrees, 2 * sweepDegrees, false,
                    Offset(center.x - r, y), Size(2 * r, 2 * r * bend),
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
        }
    }
}

@Composable
internal fun ArcAction(bend: Float, content: @Composable () -> Unit) {
    val reveal = ((bend - 0.65f) / 0.35f).coerceIn(0f, 1f)
    if (reveal == 0f) return
    Box(
        Modifier.padding(bottom = (16.dp + ToolArc.sendPadding) * bend).size(64.dp)
            .graphicsLayer {
                alpha = reveal
                scaleX = 0.65f + 0.35f * reveal
                scaleY = scaleX
            },
        propagateMinConstraints = true,
    ) { content() }
}

@Composable
internal fun EditorArc(bend: Float = 1f, doneLabel: String, onDone: () -> Unit, content: @Composable () -> Unit) {
    Box(contentAlignment = Alignment.BottomCenter) {
        EditorStrip(bend, content)
        ArcAction(bend) {
            FilledIconButton(onClick = onDone, enabled = bend >= 0.95f) {
                Icon(Icons.Rounded.Check, doneLabel, Modifier.size(28.dp))
            }
        }
    }
}

@Composable
private fun EditorStrip(bend: Float, content: @Composable () -> Unit) {
    val surface = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.96f)
    val inset = 16.dp + ToolArc.sendPadding + ToolArc.inset
    val height = (56 + 36 * bend).dp
    Layout(
        content = {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, content = content)
        },
        modifier = Modifier.padding(bottom = 8.dp + (inset - 8.dp) * bend)
            .size(ToolArc.width, height).drawBehind { ToolArc.draw(this, 1f, bend, surface) },
    ) { children, constraints ->
        val buttons = children.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            buttons.forEachIndexed { slot, button ->
                val x = ToolArc.slotX(1f, slot)
                val y = ToolArc.slotY(1f, bend, slot)
                button.place(
                    (constraints.maxWidth - button.width) / 2 + x.dp.roundToPx(),
                    y.dp.roundToPx() - button.height / 2,
                )
            }
        }
    }
}
