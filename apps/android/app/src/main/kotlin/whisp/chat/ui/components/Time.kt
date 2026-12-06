package whisp.chat.ui.components

import android.text.format.DateUtils
import java.time.Instant

/** "2 min. ago", "Yesterday", ... in the user's locale. */
fun Instant.relativeToNow(now: Instant = Instant.now()): String =
    DateUtils.getRelativeTimeSpanString(
        toEpochMilli(),
        maxOf(now.toEpochMilli(), toEpochMilli()),
        DateUtils.MINUTE_IN_MILLIS,
        DateUtils.FORMAT_ABBREV_RELATIVE,
    ).toString()
