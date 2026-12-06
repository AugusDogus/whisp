package whisp.chat.ui.components

import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.stringResource
import whisp.chat.R
import java.time.Duration
import java.time.Instant

/** "Just now", "2 min. ago", "Yesterday", ... in the user's locale. */
@Composable
@ReadOnlyComposable
fun Instant.relativeToNow(now: Instant = Instant.now()): String {
    // DateUtils says "0 min. ago" for the first minute, which reads machine-made.
    if (Duration.between(this, now) < Duration.ofMinutes(1)) return stringResource(R.string.time_just_now)
    return DateUtils.getRelativeTimeSpanString(
        toEpochMilli(),
        maxOf(now.toEpochMilli(), toEpochMilli()),
        DateUtils.MINUTE_IN_MILLIS,
        DateUtils.FORMAT_ABBREV_RELATIVE,
    ).toString()
}
