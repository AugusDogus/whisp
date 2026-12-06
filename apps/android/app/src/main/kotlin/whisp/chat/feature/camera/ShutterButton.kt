package whisp.chat.feature.camera

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import whisp.chat.ui.components.MorphShape
import kotlin.math.ceil

/**
 * The shutter: a white disc in a ring. Pressing squeezes it and morphs the disc into
 * a scalloped cookie (expressive spatial spring); while the photo is being written
 * the cookie spins in the theme's primary color.
 */
@Composable
fun ShutterButton(
    onClick: () -> Unit,
    capturing: Boolean,
    enabled: Boolean,
    label: String,
    capturingLabel: String,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val morph = remember { Morph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided) }
    val motion = MaterialTheme.motionScheme
    val progress by animateFloatAsState(
        targetValue = if (pressed || capturing) 1f else 0f,
        animationSpec = motion.fastSpatialSpec(),
        label = "shutter-morph",
    )
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.84f else 1f,
        animationSpec = motion.fastSpatialSpec(),
        label = "shutter-scale",
    )
    val fill by animateColorAsState(
        targetValue = when {
            capturing -> MaterialTheme.colorScheme.primary
            enabled -> Color.White
            else -> Color.White.copy(alpha = 0.4f)
        },
        animationSpec = motion.fastEffectsSpec(),
        label = "shutter-fill",
    )
    val rotation = remember { Animatable(0f) }
    LaunchedEffect(capturing) {
        if (capturing) {
            rotation.animateTo(
                rotation.value + 360f,
                infiniteRepeatable(tween(1_200, easing = LinearEasing)),
            )
        } else if (rotation.value != 0f) {
            // Finish the current turn instead of unwinding, then reset.
            rotation.animateTo(ceil(rotation.value / 360f) * 360f, motion.defaultSpatialSpec())
            rotation.snapTo(0f)
        }
    }
    Box(
        modifier = modifier
            .size(88.dp)
            .border(4.dp, Color.White, CircleShape)
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled && !capturing,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                contentDescription = label
                if (capturing) stateDescription = capturingLabel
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
                .clip(MorphShape(morph, progress))
                .background(fill),
        )
    }
}
