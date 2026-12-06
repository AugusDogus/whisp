package whisp.chat.feature.friends

import org.junit.Assert.assertEquals
import org.junit.Test
import whisp.chat.core.Friend
import whisp.chat.core.GroupSummary
import whisp.chat.core.InboxItem
import whisp.chat.core.MediaKind
import java.time.Instant

class NewRailTest {
    private val now = Instant.parse("2026-12-05T12:00:00Z")

    private val state = FriendsUiState(
        friends = listOf(Friend("u1", "maya", null, 4u, unreadCount = 2u), Friend("u2", "theo", null, 0u)),
        groups = listOf(GroupSummary("g1", "crew", 3u, emptyList(), now.minusSeconds(30), false, 1u)),
        inbox = listOf(
            InboxItem("d1", "m1", "u1", "maya", now.minusSeconds(300), MediaKind.PHOTO),
            InboxItem("d2", "m2", "u1", "maya", now.minusSeconds(200), MediaKind.VIDEO),
            InboxItem("d3", "m3", "x9", "stranger", now.minusSeconds(10), MediaKind.PHOTO),
        ),
        loading = false,
    )

    @Test
    fun `friends, strangers and groups with unopened whisps, newest first`() {
        assertEquals(listOf("rail-x9", "rail-group-g1", "rail-u1"), state.newRail.map { it.key })
        val maya = state.newRail.last() as RailItem.FromFriend
        assertEquals(MediaKind.VIDEO, maya.kind)
        assertEquals(2, maya.count)
    }

    @Test
    fun `the rail steps aside while searching`() {
        assertEquals(emptyList<RailItem>(), state.copy(query = "ma").newRail)
    }

    @Test
    fun `total unread counts direct and group whisps`() {
        assertEquals(4, state.totalUnread)
    }
}
