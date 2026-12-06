package whisp.chat.feature.camera

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.ui.Alignment
import whisp.chat.ui.theme.WhispTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import whisp.chat.ui.components.MorphShape
import kotlin.math.ceil

/** What the shutter is doing right now. */
sealed interface ShutterState {
    data object Idle : ShutterState

    /** A photo is being written. */
    data object Capturing : ShutterState

    /** Hold-to-record in progress; [progress] runs 0..1 toward the duration limit. */
    data class Recording(val progress: Float) : ShutterState
}

data class ShutterLabels(
    val photo: String,
    val capturing: String,
    val startRecording: String,
    val stopRecording: String,
    val recording: String,
)

/**
 * The shutter: a white disc in a ring. Tap for a photo; hold to record a video and
 * release to stop. Pressing squeezes it and morphs the disc into a scalloped cookie
 * (expressive spatial spring); recording morphs it into a rounded stop square in
 * the theme's primary color while the ring fills toward the time limit. While a
 * photo is being written the cookie spins.
 */
@Composable
fun ShutterButton(
    state: ShutterState,
    enabled: Boolean,
    canRecord: Boolean,
    labels: ShutterLabels,
    onTap: () -> Unit,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit,
    modifier: Modifier = Modifier,
    /** The next capture already has a recipient: the ring glows ember. */
    addressed: Boolean = false,
) {
    var pressed by remember { mutableStateOf(false) }
    val recording = state is ShutterState.Recording
    val capturing = state == ShutterState.Capturing
    val toCookie = remember { Morph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided) }
    val toStop = remember { Morph(MaterialShapes.Circle, MaterialShapes.Square) }
    val motion = MaterialTheme.motionScheme
    val cookieProgress by animateFloatAsState(
        targetValue = if ((pressed && !recording) || capturing) 1f else 0f,
        animationSpec = motion.fastSpatialSpec(),
        label = "shutter-morph",
    )
    val stopProgress by animateFloatAsState(
        targetValue = if (recording) 1f else 0f,
        animationSpec = motion.defaultSpatialSpec(),
        label = "shutter-stop",
    )
    val scale by animateFloatAsState(
        targetValue = when {
            recording -> 0.5f
            pressed -> 0.84f
            else -> 1f
        },
        animationSpec = motion.defaultSpatialSpec(),
        label = "shutter-scale",
    )
    val ember = WhispTheme.brand.ember
    val ringColor by animateColorAsState(
        targetValue = if (addressed) ember else Color.White,
        animationSpec = motion.defaultEffectsSpec(),
        label = "shutter-ring",
    )
    val fill by animateColorAsState(
        targetValue = when {
            recording || capturing -> ember
            enabled -> Color.White
            else -> Color.White.copy(alpha = 0.4f)
        },
        animationSpec = motion.fastEffectsSpec(),
        label = "shutter-fill",
    )
    val rotation = remember { Animatable(0f) }
    LaunchedEffect(capturing) {
        if (capturing) {
            rotation.animateTo(rotation.value + 360f, infiniteRepeatable(tween(1_200, easing = LinearEasing)))
        } else if (rotation.value != 0f) {
            // Finish the current turn instead of unwinding, then reset.
            rotation.animateTo(ceil(rotation.value / 360f) * 360f, motion.defaultSpatialSpec())
            rotation.snapTo(0f)
        }
    }
    val progress = (state as? ShutterState.Recording)?.progress ?: 0f
    val currentTap by rememberUpdatedState(onTap)
    val currentHoldStart by rememberUpdatedState(onHoldStart)
    val currentHoldEnd by rememberUpdatedState(onHoldEnd)
    val active = enabled && !capturing
    Box(modifier = modifier.size(88.dp), contentAlignment = Alignment.Center) {
    if (recording) {
        // The take's time limit as an expressive wavy ring (spec 5.4).
        CircularWavyProgressIndicator(
            progress = { progress },
            color = ember,
            trackColor = Color.White.copy(alpha = 0.3f),
            wavelength = 20.dp,
            modifier = Modifier.size(88.dp),
        )
    }
    Box(
        modifier = Modifier
            .size(88.dp)
            .drawBehind {
                if (!recording) {
                    val stroke = 4.dp.toPx()
                    drawCircle(ringColor, radius = size.minDimension / 2 - stroke / 2, style = Stroke(stroke))
                }
            }
            .clip(CircleShape)
            .pointerInput(active, canRecord) {
                if (!active) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown()
                    pressed = true
                    val up = if (canRecord) {
                        withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }
                    } else {
                        waitForUpOrCancellation()
                    }
                    if (up != null || !canRecord) {
                        pressed = false
                        if (up != null) currentTap()
                    } else {
                        currentHoldStart()
                        waitForUpOrCancellation()
                        pressed = false
                        currentHoldEnd()
                    }
                }
            }
            .semantics {
                role = Role.Button
                // While recording, activating the shutter stops the recording.
                val clickLabel = if (recording) labels.stopRecording else labels.photo
                contentDescription = clickLabel
                when (state) {
                    ShutterState.Capturing -> stateDescription = labels.capturing
                    is ShutterState.Recording -> stateDescription = labels.recording
                    ShutterState.Idle -> Unit
                }
                if (active) {
                    onClick(label = clickLabel) {
                        if (recording) currentHoldEnd() else currentTap()
                        true
                    }
                    if (canRecord) {
                        customActions = listOf(
                            CustomAccessibilityAction(if (recording) labels.stopRecording else labels.startRecording) {
                                if (recording) currentHoldEnd() else currentHoldStart()
                                true
                            },
                        )
                    }
                }
            }
            .padding(9.dp),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    rotationZ = rotation.value % 360f
                }
                .clip(if (stopProgress > 0f) MorphShape(toStop, stopProgress) else MorphShape(toCookie, cookieProgress))
                .background(fill),
        )
    }
    }
}
