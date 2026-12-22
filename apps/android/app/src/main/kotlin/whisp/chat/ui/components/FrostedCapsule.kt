package whisp.chat.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule

@Composable
internal fun Modifier.frostedCapsule(
    backdrop: LayerBackdrop,
    blurRadius: Dp = 32.dp,
    tintAlpha: Float = 0.55f,
): Modifier {
    val scheme = MaterialTheme.colorScheme
    val tint = scheme.surfaceContainer.copy(alpha = tintAlpha)
    val edge = scheme.outlineVariant.copy(alpha = 0.35f)
    return drawBackdrop(
        backdrop = backdrop,
        shape = { Capsule() },
        effects = { blur(blurRadius.toPx()) },
        highlight = null,
        // Material's level-2 elevation.
        shadow = { Shadow(radius = 12.dp, offset = DpOffset(0.dp, 3.dp), color = Color.Black.copy(alpha = 0.18f)) },
        onDrawSurface = { drawRect(tint) },
        // A hairline edge so the capsule holds its shape over light pages.
        onDrawFront = {
            drawRoundRect(edge, cornerRadius = CornerRadius(size.height / 2f), style = Stroke(width = 1.dp.toPx()))
        },
    )
}
