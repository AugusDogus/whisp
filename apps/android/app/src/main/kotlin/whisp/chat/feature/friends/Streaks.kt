package whisp.chat.feature.friends

import whisp.chat.core.Friend
import java.time.Duration
import java.time.Instant

private val AtRiskWindow: Duration = Duration.ofHours(4)

/** Whole hours (rounded up) until the streak expires, while the server reports it at risk. */
fun Friend.streakHoursLeft(now: Instant): Long? {
    val expires = streakExpiresAt ?: return null
    if (streak == 0u || bothSentToday || !expires.isAfter(now)) return null
    val minutes = Duration.between(now, expires).toMinutes()
    return (minutes + 59) / 60
}

/** Expo's hourglass rule: a visible streak with under four hours left and today not yet safe. */
fun Friend.streakAtRisk(now: Instant): Boolean {
    val expires = streakExpiresAt ?: return false
    if (streak == 0u || bothSentToday || !expires.isAfter(now)) return false
    return Duration.between(now, expires) < AtRiskWindow
}
