package whisp.chat.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HourglassBottom
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import whisp.chat.R
import whisp.chat.ui.app.pageAmbientMotion
import whisp.chat.ui.theme.WhispTheme

/**
 * Flame and day count. While the streak is about to expire, the flame sits on a
 * neutral Sunny that wiggles twice every 8 s, with an hourglass in the signal
 * ink: running out is a nudge, not an error.
 */
@Composable
fun StreakBadge(days: UInt, hoursLeft: Long?, modifier: Modifier = Modifier) {
    val count = days.toInt()
    val description = if (hoursLeft != null) {
        pluralStringResource(R.plurals.streak_at_risk, count, count, hoursLeft.toInt())
    } else {
        pluralStringResource(R.plurals.send_streak, count, count)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = modifier.clearAndSetSemantics { contentDescription = description },
    ) {
        if (hoursLeft != null) {
            AtRiskFlame()
        } else {
            Icon(
                Icons.Rounded.LocalFireDepartment,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(18.dp),
            )
        }
        Text(
            count.toString(),
            style = MaterialTheme.typography.labelLargeEmphasized.copy(fontFeatureSettings = "tnum"),
        )
        if (hoursLeft != null) {
            Icon(
                Icons.Rounded.HourglassBottom,
                contentDescription = null,
                tint = WhispTheme.signalInk,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
private fun AtRiskFlame() {
    val wiggle = remember { Animatable(0f) }
    if (pageAmbientMotion) {
        LaunchedEffect(Unit) {
            while (true) {
                delay(8_000)
                repeat(2) {
                    wiggle.animateTo(6f, tween(90))
                    wiggle.animateTo(-6f, tween(140))
                }
                wiggle.animateTo(0f, tween(90))
            }
        }
    }
    val shape = MaterialShapes.Sunny.toShape()
    Box(
        modifier = Modifier
            .size(22.dp)
            .graphicsLayer { rotationZ = wiggle.value }
            .background(MaterialTheme.colorScheme.surfaceContainerHighest, shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Rounded.LocalFireDepartment,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(14.dp),
        )
    }
}
