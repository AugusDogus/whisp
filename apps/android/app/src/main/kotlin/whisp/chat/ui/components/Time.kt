package whisp.chat.ui.components

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import whisp.chat.R
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One compact relative time on both apps: "Just now", "2m ago", "3h ago", "4d ago", "2w ago", then "Nov 3". */
object RelativeTime {
    fun short(resources: Resources, at: Instant, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
        val minutes = Duration.between(at, now).toMinutes()
        if (minutes < 1) return resources.getString(R.string.time_just_now)
        if (minutes < 60) return resources.getString(R.string.time_minutes_ago, minutes)
        val hours = minutes / 60
        if (hours < 24) return resources.getString(R.string.time_hours_ago, hours)
        val days = hours / 24
        if (days < 7) return resources.getString(R.string.time_days_ago, days)
        val weeks = days / 7
        if (weeks < 5) return resources.getString(R.string.time_weeks_ago, weeks)
        return DateTimeFormatter.ofPattern("MMM d", resources.configuration.locales[0]).withZone(zone).format(at)
    }
}

@Composable
@ReadOnlyComposable
fun Instant.relativeToNow(now: Instant = Instant.now()): String {
    LocalConfiguration.current
    return RelativeTime.short(LocalResources.current, this, now)
}
