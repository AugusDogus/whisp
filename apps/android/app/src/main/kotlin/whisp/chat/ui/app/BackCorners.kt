package whisp.chat.ui.app

import androidx.compose.animation.EnterExitState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.ui.LocalNavAnimatedContentScope

/** How round a leaving screen's corners get by the end of a back gesture (spec 7.2). */
private val BackCornerRadius = 28.dp

/**
 * Rounds the leaving screen's corners as it goes, following the back gesture's
 * progress (0 to 28dp), so predictive back reads as the card lifting away.
 * [active] is read per frame: false for top-level switches and under reduce motion.
 */
@Composable
fun rememberBackCornerDecorator(active: () -> Boolean): NavEntryDecorator<NavKey> {
    val currentActive by rememberUpdatedState(active)
    return remember { backCornerDecorator { currentActive() } }
}

private fun backCornerDecorator(active: () -> Boolean): NavEntryDecorator<NavKey> =
    NavEntryDecorator { entry ->
        val transition = LocalNavAnimatedContentScope.current.transition
        Box(
            Modifier.graphicsLayer {
                val total = transition.totalDurationNanos
                val leaving = transition.targetState == EnterExitState.PostExit
                val progress = if (leaving && total > 0 && active()) {
                    (transition.playTimeNanos.toFloat() / total).coerceIn(0f, 1f)
                } else {
                    0f
                }
                if (progress > 0f) {
                    shape = RoundedCornerShape(BackCornerRadius * progress)
                    clip = true
                } else {
                    clip = false
                }
            },
        ) { entry.Content() }
    }
