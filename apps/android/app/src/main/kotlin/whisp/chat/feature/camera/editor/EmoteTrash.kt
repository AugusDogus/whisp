package whisp.chat.feature.camera.editor

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.toSize
import whisp.chat.R
import whisp.chat.ui.theme.LocalReduceMotion

/** Only the phase is observed by the controls. Pointer samples stay in the preview. */
internal class EmoteTrash {
    enum class Phase { Hidden, Dragging, Snapped }

    var phase by mutableStateOf(Phase.Hidden)
    private var sendCenter: Offset? = null
    private var origin = Offset.Zero
    private val center get() = sendCenter?.minus(origin)

    fun placeSend(layout: LayoutCoordinates) {
        sendCenter = layout.localToRoot(layout.size.toSize().center)
    }

    fun placeCanvas(layout: LayoutCoordinates) {
        origin = layout.positionInRoot()
    }

    // Measure from the finger, never the attracted preview. A larger exit radius
    // prevents jitter at the boundary from firing another threshold haptic.
    fun preview(finger: Offset, free: Anchor, size: Size, density: Float): Anchor {
        val bin = center ?: return free
        val distance = (finger - bin).getDistance() / density
        val snapped = distance <= if (phase == Phase.Snapped) 78f else 54f
        phase = if (snapped) Phase.Snapped else Phase.Dragging
        val destination = Offset(bin.x / size.width, bin.y / size.height)
        if (snapped) return free.copy(center = destination, scale = 0.3f)
        val pull = ((96f - distance) / 42f).coerceIn(0f, 1f)
        return free.copy(center = lerp(free.center, destination, 0.5f * pull * pull))
    }

    @Composable
    fun Target() {
        if (phase == Phase.Hidden) return
        val bin = center ?: return
        val snapped = phase == Phase.Snapped
        val scale by animateFloatAsState(
            if (snapped) 1.16f else 1f, tween(if (LocalReduceMotion.current) 0 else 120), label = "Emote trash",
        )
        Box(
            Modifier.absoluteOffset { (bin - Offset(32.dp.toPx(), 32.dp.toPx())).round() }
                .size(64.dp)
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .background(if (snapped) Color(0xFFCF2533) else Color.Black.copy(alpha = 0.72f), CircleShape)
                .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.DeleteOutline,
                stringResource(if (snapped) R.string.emote_trash_release else R.string.emote_trash_drag),
                Modifier.size(28.dp),
                tint = Color.White,
            )
        }
    }
}
