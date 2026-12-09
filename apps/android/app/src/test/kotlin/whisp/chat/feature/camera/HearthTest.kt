package whisp.chat.feature.camera

import org.junit.Assert.assertEquals
import org.junit.Test
import whisp.chat.core.Friend
import whisp.chat.core.GroupSummary
import whisp.chat.core.InboxItem
import whisp.chat.core.MediaKind
import whisp.chat.feature.send.SendTarget
import java.time.Instant

class HearthTest {
    private val now = Instant.parse("2026-12-05T12:00:00Z")
    private val maya = Friend("u1", "maya", "https://cdn.example/m.png", 3u)

    @Test
    fun `faces are the newest direct senders and whisps open oldest first`() {
        val inbox = listOf(
            InboxItem("d2", "m2", "u1", "maya", now.minusSeconds(60), MediaKind.PHOTO),
            InboxItem("d1", "m1", "u2", "stranger", now.minusSeconds(120), MediaKind.VIDEO),
            InboxItem("d3", "m3", "u1", "maya", now, MediaKind.PHOTO),
            InboxItem("g1", "mg", "u3", "theo", now, MediaKind.PHOTO, groupId = "crew"),
        )

        val hearth = Hearth.of(count = 4, inbox = inbox, friends = listOf(maya))

        // "4 new", the Friends badge's count: a tap opens the group whisp too.
        assertEquals(4, hearth.count)
        assertEquals(listOf("u1", "u2"), hearth.faces.map { it.id })
        assertEquals(listOf("d1", "d2", "d3"), hearth.direct.map { it.deliveryId })
        // Reply only where it can be delivered: friends, not strangers.
        assertEquals(SendTarget.Friend("u1", "maya", "https://cdn.example/m.png"), hearth.direct[1].replyTo)
        assertEquals(null, hearth.direct[0].replyTo)
    }

    @Test
    fun `the count is the Friends badge's, direct and group whisps together`() {
        // Seen on device: "4 new" in the pill beside a Friends badge of 5.
        val inbox = listOf(
            InboxItem("d1", "m1", "u1", "maya", now.minusSeconds(60), MediaKind.PHOTO),
            InboxItem("d2", "m2", "u1", "maya", now, MediaKind.PHOTO),
        )
        val groups = listOf(GroupSummary("g1", "sunday hike", 5u, emptyList(), now, false, 3u))

        val hearth = Hearth.of(count = 5, inbox = inbox, friends = listOf(maya), groups = groups)

        assertEquals(5, hearth.count)
        assertEquals(listOf(SendTarget.Group("g1", "sunday hike")), hearth.groups)
    }

    @Test
    fun `only group whisps waiting leaves nothing to open directly`() {
        val inbox = listOf(InboxItem("g1", "mg", "u3", "theo", now, MediaKind.PHOTO, groupId = "crew"))

        val hearth = Hearth.of(count = 1, inbox = inbox, friends = emptyList())

        assertEquals(1, hearth.count)
        assertEquals(emptyList<Any>(), hearth.direct)
    }

    @Test
    fun `groups with unopened whisps show after the people, newest first`() {
        // Only group whisps waiting used to leave a bare ember dot beside "2 new" (spec 5.4).
        val inbox = listOf(InboxItem("d1", "m1", "u1", "maya", now.minusSeconds(60), MediaKind.PHOTO))
        val groups = listOf(
            GroupSummary("g1", "crew", 3u, emptyList(), now.minusSeconds(600), false, 2u),
            GroupSummary("g2", "quiet", 3u, emptyList(), now, false, 0u),
            GroupSummary("g3", "sunday hike", 5u, emptyList(), now.minusSeconds(30), false, 1u),
        )

        val hearth = Hearth.of(count = 4, inbox = inbox, friends = listOf(maya), groups = groups)

        assertEquals(listOf("u1", "g3", "g1"), hearth.faces.map { it.id })
        assertEquals("sunday hike", hearth.faces[1].name)
    }
}
