package whisp.chat.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import whisp.chat.ui.theme.WhispTheme

/**
 * A face that becomes a cookie when picked (Circle to Cookie9, fast spatial
 * spring), with an ember ring and a check that pops in.
 */
@Composable
fun SelectableFace(
    selected: Boolean,
    size: Dp,
    modifier: Modifier = Modifier,
    group: Boolean = false,
    /** The surface the face sits on: the check badge's cutout. */
    background: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    face: @Composable () -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    val progress by animateFloatAsState(if (selected) 1f else 0f, motion.fastSpatialSpec(), label = "pick")
    val restShape = if (group) MaterialShapes.Clover4Leaf else MaterialShapes.Circle
    val morph = remember(group) { Morph(restShape, MaterialShapes.Cookie9Sided) }
    val ember = WhispTheme.brand.ember
    val outline = MaterialShapes.Cookie9Sided.toShape()
    Box(modifier.size(size + 10.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(size + 10.dp)
                .drawBehind {
                    if (progress > 0.01f) {
                        val o = outline.createOutline(this.size, layoutDirection, this)
                        drawOutline(o, ember.copy(alpha = progress.coerceIn(0f, 1f)), style = Stroke(3.dp.toPx()))
                    }
                },
        )
        Box(
            Modifier
                .size(size)
                .graphicsLayer {
                    shape = MorphShape(morph, progress.coerceIn(0f, 1f))
                    clip = true
                },
            contentAlignment = Alignment.Center,
        ) { face() }
        val check by animateFloatAsState(if (selected) 1f else 0f, motion.fastSpatialSpec(), label = "check")
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .size(24.dp)
                .graphicsLayer {
                    scaleX = check.coerceAtLeast(0f)
                    scaleY = check.coerceAtLeast(0f)
                    alpha = check.coerceIn(0f, 1f)
                }
                .background(background, CircleShape)
                .padding(2.dp)
                .background(ember, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Check, contentDescription = null, tint = WhispTheme.brand.onEmber, modifier = Modifier.size(15.dp))
        }
    }
}
