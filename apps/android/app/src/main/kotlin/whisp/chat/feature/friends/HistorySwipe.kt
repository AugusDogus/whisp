package whisp.chat.feature.friends

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import whisp.chat.ui.components.rememberWhispHaptics
import whisp.chat.ui.theme.LocalReduceMotion
import kotlin.math.abs
import kotlin.math.roundToInt

/** Only take a leading swipe. The list and home pager still own vertical and trailing drags. */
@Composable
internal fun HistorySwipe(onHistory: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val open by rememberUpdatedState(onHistory)
    val haptics = rememberWhispHaptics()
    val reduceMotion = LocalReduceMotion.current
    val scope = rememberCoroutineScope()
    var reveal by remember { mutableFloatStateOf(0f) }
    val threshold = 80.dp
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    Box(
        modifier.clipToBounds().pointerInput(haptics, reduceMotion, direction) {
            val target = threshold.toPx()
            var reset: Job? = null
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var dragging = false
                try {
                    while (true) {
                        val change = awaitPointerEvent().changes.singleOrNull() ?: break
                        if (change.isConsumed) break
                        val delta = change.position - down.position
                        val distance = delta.x * direction
                        if (!change.pressed) {
                            if (dragging && distance >= target) open()
                            break
                        }
                        if (!dragging) {
                            if (delta.getDistance() < viewConfiguration.touchSlop) continue
                            if (distance <= abs(delta.y)) break
                            reset?.cancel()
                            dragging = true
                        }
                        change.consume()
                        if (distance >= target && reveal < target) haptics.threshold()
                        reveal = distance.coerceIn(0f, target)
                    }
                } finally {
                    if (dragging) {
                        if (reduceMotion) reveal = 0f
                        else reset = scope.launch {
                            animate(reveal, 0f, animationSpec = tween(160)) { value, _ -> reveal = value }
                        }
                    }
                }
            }
        },
    ) {
        Icon(
            Icons.Rounded.History,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.align(Alignment.CenterStart).size(threshold, 24.dp).graphicsLayer {
                alpha = reveal / threshold.toPx()
            },
        )
        Box(Modifier.offset { IntOffset(reveal.roundToInt(), 0) }) { content() }
    }
}
