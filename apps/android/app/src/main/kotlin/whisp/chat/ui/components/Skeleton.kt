package whisp.chat.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import whisp.chat.ui.theme.WhispTheme

/**
 * Placeholder list rows while something loads (spec 3.8: never a lone spinner):
 * [count] segmented rows of a face and two text bars, pulsing gently (still when
 * motion is off). TalkBack hears [label] once instead of empty rows.
 */
@Composable
fun SkeletonRows(
    label: String,
    modifier: Modifier = Modifier,
    count: Int = 5,
    face: Dp = 40.dp,
    faceShape: Shape = CircleShape,
    rowColor: Color = MaterialTheme.colorScheme.surface,
) {
    val fill = MaterialTheme.colorScheme.surfaceContainerHighest
    Column(
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        modifier = modifier
            .fillMaxWidth()
            .skeletonPulse()
            .clearAndSetSemantics { contentDescription = label },
    ) {
        repeat(count) { index ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(rowColor, ListItemDefaults.segmentedShapes(index = index, count = count).shape)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Box(Modifier.size(face).background(fill, faceShape))
                Spacer(Modifier.width(16.dp))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SkeletonBar(width = NameWidths[index % NameWidths.size], color = fill, height = 14.dp)
                    SkeletonBar(width = LineWidths[index % LineWidths.size], color = fill)
                }
            }
        }
    }
}

/** One rounded text placeholder. */
@Composable
fun SkeletonBar(width: Dp, color: Color, modifier: Modifier = Modifier, height: Dp = 12.dp) {
    Box(
        modifier
            .width(width)
            .height(height)
            .background(color, RoundedCornerShape(50)),
    )
}

/** The shared placeholder breathing: 900 ms down to 55% and back, off when motion is. */
@Composable
fun Modifier.skeletonPulse(): Modifier {
    if (!WhispTheme.ambientMotion) return this
    val pulse = rememberInfiniteTransition(label = "skeleton").animateFloat(
        initialValue = 1f,
        targetValue = 0.55f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "pulse",
    )
    return graphicsLayer { alpha = pulse.value }
}

private val NameWidths = listOf(96.dp, 72.dp, 120.dp, 84.dp, 104.dp)
private val LineWidths = listOf(140.dp, 168.dp, 120.dp, 152.dp, 132.dp)
