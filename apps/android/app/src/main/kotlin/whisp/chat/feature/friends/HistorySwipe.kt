package whisp.chat.feature.friends

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import whisp.chat.core.Friend
import whisp.chat.core.HistoryFilter
import whisp.chat.ui.theme.LocalReduceMotion
import kotlin.math.abs
import kotlin.math.roundToInt

internal val LocalHistoryNavigation = staticCompositionLocalOf<HistoryNavigation?> { null }

/** Only the friend under the initial touch has a page to the left of Friends. */
internal class HistoryNavigation(
    private val scope: CoroutineScope,
) {
    var reduceMotion = false
    var width = 0
    var friend by mutableStateOf<Friend?>(null)
        private set
    var initialFilter = HistoryFilter.ALL
        private set
    var isOpen by mutableStateOf(false)
        private set
    private var progress by mutableFloatStateOf(0f)
    private var animation: Job? = null

    fun offset() = (progress * width).roundToInt()

    fun reset() {
        animation?.cancel()
        friend = null
        isOpen = false
        progress = 0f
    }

    fun open(person: Friend, filter: HistoryFilter = HistoryFilter.ALL) {
        if (begin(person)) {
            initialFilter = filter
            settle(true)
        }
    }

    fun begin(person: Friend?): Boolean {
        if (animation?.isActive == true || width <= 0) return false
        if (person == null) return isOpen
        if (friend != null) return false
        initialFilter = HistoryFilter.ALL
        friend = person
        return true
    }

    fun drag(distance: Float) {
        if (reduceMotion || width == 0) return
        val fraction = (distance / width).coerceIn(0f, 1f)
        progress = if (isOpen) 1f - fraction else fraction
    }

    fun settle(open: Boolean) {
        if (friend == null) return
        animation?.cancel()
        isOpen = open
        val target = if (open) 1f else 0f
        animation = scope.launch {
            if (reduceMotion) progress = target
            else animate(progress, target, animationSpec = tween(250)) { value, _ -> progress = value }
            if (!open) friend = null
        }
    }
}

/** Move the home chrome with the list. Keeping it mounted preserves search and scroll position. */
@Composable
internal fun HistoryPages(
    enabled: Boolean,
    source: HistorySource,
    composing: Boolean,
    onSendTo: ((Friend) -> Unit)?,
    onProfile: ((Friend) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val still = LocalReduceMotion.current
    val history = remember(scope) { HistoryNavigation(scope) }
    SideEffect { history.reduceMotion = still }
    LaunchedEffect(enabled, composing) { if (!enabled && !composing) history.reset() }
    Box(Modifier.fillMaxSize().onSizeChanged { history.width = it.width }) {
        Box(
            Modifier.offset { IntOffset(if (composing) 0 else history.offset(), 0) }
                .then(if (history.isOpen && !composing) Modifier.clearAndSetSemantics {} else Modifier),
        ) {
            CompositionLocalProvider(LocalHistoryNavigation provides history) { content() }
        }
        history.friend?.let { person ->
            BackHandler(enabled = !composing) { history.settle(false) }
            Box(
                Modifier.offset { IntOffset((if (composing) 0 else history.offset()) - history.width, 0) }
                    .then(if (composing) Modifier.clearAndSetSemantics {} else Modifier.historySwipe(history, friend = null)),
            ) {
                FriendHistoryScreen(
                    person, source, active = !composing, initialFilter = history.initialFilter,
                    onProfile = if (onProfile != null && history.isOpen && enabled) ({ onProfile(person) }) else null,
                    onSend = if (onSendTo != null && history.isOpen && enabled) ({ onSendTo(person) }) else null,
                )
            }
        }
    }
}

/** A null friend means a return swipe on the History page. */
@Composable
internal fun Modifier.historySwipe(history: HistoryNavigation?, friend: Friend?): Modifier {
    if (history == null) return this
    val returning = friend == null
    val sign = if (returning == (LocalLayoutDirection.current == LayoutDirection.Ltr)) -1 else 1
    return pointerInput(history, friend?.id, sign) {
        val fling = 500.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var commit = false
            var distance = 0f
            var velocity: VelocityTracker? = null
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.singleOrNull() ?: break
                    if (change.isConsumed) break
                    // The row itself moves under the pointer. Integrate deltas in the same frame.
                    distance += sign * change.positionChange().x
                    if (!change.pressed) {
                        val tracker = velocity ?: break
                        tracker.addPosition(change.uptimeMillis, down.position.copy(x = down.position.x + distance))
                        val speed = tracker.calculateVelocity().x
                        commit = distance >= 24.dp.toPx() &&
                            (speed > fling || (distance >= history.width / 3f && speed > -fling))
                        break
                    }
                    if (velocity == null) {
                        val delta = change.position - down.position
                        if (delta.getDistance() < viewConfiguration.touchSlop) continue
                        if (distance <= abs(delta.y) * 1.5f || !history.begin(friend)) break
                        velocity = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
                    }
                    velocity.addPosition(change.uptimeMillis, down.position.copy(x = down.position.x + distance))
                    change.consume()
                    history.drag(distance)
                }
            } finally {
                if (velocity != null) history.settle(open = if (returning) !commit else commit)
            }
        }
    }
}
