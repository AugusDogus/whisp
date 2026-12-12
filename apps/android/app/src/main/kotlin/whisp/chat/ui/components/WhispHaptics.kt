package whisp.chat.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * whisp's haptic vocabulary (design spec section 8) over the platform constants.
 * Each one pairs with a visible change; none fire on scroll or passive updates.
 * `performHapticFeedback` already respects the system touch-feedback setting.
 */
@Immutable
class WhispHaptics(private val feedback: HapticFeedback) {
    /** Photo taken, send queued, delivered, reveal, save, reply, sign-in success. */
    fun confirm() = feedback.performHapticFeedback(HapticFeedbackType.Confirm)

    /** Failure, paused send, recording hit its limit, sign-in failure. */
    fun reject() = feedback.performHapticFeedback(HapticFeedbackType.Reject)

    /** A recipient picked or unpicked. */
    fun toggle(on: Boolean) =
        feedback.performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)

    /** Tab change, viewer advance, zoom stop, every 10 s of recording. */
    fun tick() = feedback.performHapticFeedback(HapticFeedbackType.SegmentTick)

    /** Continuous changes such as pinch zoom across stops. */
    fun frequentTick() = feedback.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)

    /** A swipe action crossed its threshold. */
    fun threshold() = feedback.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)

    /** Recording released, burn starts. */
    fun gestureEnd() = feedback.performHapticFeedback(HapticFeedbackType.GestureEnd)

    /** Recording starts. */
    fun longPress() = feedback.performHapticFeedback(HapticFeedbackType.LongPress)

    /** A new whisp arrived while the camera is on screen. */
    fun contextClick() = feedback.performHapticFeedback(HapticFeedbackType.ContextClick)
}

@Composable
fun rememberWhispHaptics(): WhispHaptics {
    val feedback = LocalHapticFeedback.current
    return remember(feedback) { WhispHaptics(feedback) }
}
