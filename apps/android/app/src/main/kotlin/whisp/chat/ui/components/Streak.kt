package whisp.chat.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HourglassBottom
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import whisp.chat.R

/** Flame and day count, plus an hourglass while the streak is about to expire. */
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
        Icon(
            Icons.Rounded.LocalFireDepartment,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Text(count.toString(), style = MaterialTheme.typography.labelLargeEmphasized)
        if (hoursLeft != null) {
            Icon(
                Icons.Rounded.HourglassBottom,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}
