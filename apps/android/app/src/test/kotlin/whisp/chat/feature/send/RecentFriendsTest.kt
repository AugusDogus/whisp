package whisp.chat.feature.send

import org.junit.Assert.assertEquals
import org.junit.Test
import whisp.chat.core.Friend
import whisp.chat.core.FriendActivity
import whisp.chat.core.MediaKind
import java.time.Instant

class RecentFriendsTest {
    private val now = Instant.parse("2026-12-05T12:00:00Z")

    @Test
    fun `streaks about to end come first, then longer streaks, then the latest exchange`() {
        val friends = listOf(
            Friend("quiet", "quiet", null, 0u),
            Friend("recent", "recent", null, 0u, activity = FriendActivity.Sent(MediaKind.PHOTO, now.minusSeconds(60), opened = true)),
            Friend("long", "long", null, 41u),
            Friend("risk", "risk", null, 3u, streakExpiresAt = now.plusSeconds(3_600)),
            Friend("blocked", "blocked", null, 90u, encryptionReady = false),
        )

        assertEquals(listOf("risk", "long", "recent"), recentFriends(friends, now).map { it.id })
    }
}
