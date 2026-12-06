package whisp.chat.feature.friends

import org.junit.Assert.assertEquals
import org.junit.Test
import whisp.chat.core.FailureReason
import whisp.chat.core.Friend
import whisp.chat.core.FriendActivity
import whisp.chat.core.MediaKind
import whisp.chat.core.PendingSendState
import whisp.chat.feature.send.FriendsState
import whisp.chat.feature.send.RecipientPicker
import java.time.Instant

class FriendOrderTest {
    private val now = Instant.parse("2026-12-05T12:00:00Z")

    private val friends = listOf(
        Friend("old", "old", null, 0u, activity = FriendActivity.Sent(MediaKind.PHOTO, now.minusSeconds(7_200), opened = true)),
        Friend("update", "update", null, 0u, encryptionReady = false),
        Friend("failed", "failed", null, 0u, activity = FriendActivity.SendFailed(MediaKind.PHOTO, FailureReason.OFFLINE)),
        Friend("nothing", "Nothing", null, 0u),
        Friend("new", "new", null, 0u, activity = FriendActivity.Received(MediaKind.PHOTO, now.minusSeconds(600), unread = false)),
        Friend("waiting", "waiting", null, 0u, unreadCount = 2u, activity = FriendActivity.Received(MediaKind.PHOTO, now.minusSeconds(9_000), unread = true)),
        Friend("paused", "paused", null, 0u, activity = FriendActivity.Sending(MediaKind.PHOTO, PendingSendState.BLOCKED)),
        Friend("also", "also", null, 0u),
    )

    @Test
    fun `the friends list puts waiting whisps first, then stuck sends, then the latest exchange, then name`() {
        val order = FriendsUiState(friends = friends).visibleFriends.map { it.id }

        assertEquals(listOf("waiting", "failed", "paused", "new", "old", "also", "nothing", "update"), order)
    }

    @Test
    fun `the send picker lists who can get whisps first and who must update last`() {
        val picker = RecipientPicker(FriendsState.Loaded(friends))

        assertEquals("update", picker.visibleFriends.last().id)
        assertEquals(listOf("new", "old", "waiting"), picker.visibleFriends.take(3).map { it.id })
    }
}
