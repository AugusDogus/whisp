package whisp.chat.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import whisp.chat.ui.theme.WhispTheme

/**
 * The hearth (spec 3.5): an ember glow from the top center, warm when whisps wait
 * and faint when nothing does. Strength = base x (0.35 + 0.65 x min(unread, 5) / 5),
 * base 0.25 light / 0.35 dark. Static: it never drifts.
 */
@Composable
fun Modifier.hearthGlow(unread: Int): Modifier {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val base = if (dark) 0.35f else 0.25f
    val target = base * (0.35f + 0.65f * unread.coerceIn(0, 5) / 5f)
    val alpha by animateFloatAsState(
        targetValue = target,
        animationSpec = if (WhispTheme.ambientMotion) tween(800) else tween(0),
        label = "hearth",
    )
    val ember = WhispTheme.brand.ember
    return drawBehind {
        val radius = size.width * 1.2f
        drawRect(
            brush = Brush.radialGradient(
                0f to ember.copy(alpha = alpha),
                0.45f to ember.copy(alpha = alpha * 0.4f),
                1f to Color.Transparent,
                center = Offset(size.width / 2, -size.width * 0.35f),
                radius = radius,
            ),
        )
    }
}
