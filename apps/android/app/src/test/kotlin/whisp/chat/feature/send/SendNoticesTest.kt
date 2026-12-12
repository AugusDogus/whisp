package whisp.chat.feature.send

import org.junit.Assert.assertEquals
import org.junit.Test
import whisp.chat.core.FailureReason
import whisp.chat.core.MediaKind
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxStatus
import whisp.chat.core.RecipientDelivery
import whisp.chat.core.RecipientStatus
import java.time.Instant

class SendNoticesTest {
    private val now = Instant.parse("2026-12-05T12:00:00Z")
    private val names = mapOf("a" to "Avery", "b" to "Sam")

    private fun job(id: String, status: OutboxStatus, recipients: List<String> = listOf("a", "b"), delivered: Set<String> = emptySet()) =
        OutboxItem(
            id, MediaKind.PHOTO, recipients, now, status,
            recipients = recipients.map {
                RecipientDelivery(
                    it,
                    when {
                        status != OutboxStatus.Sent -> RecipientStatus.PENDING
                        it in delivered -> RecipientStatus.DELIVERED
                        else -> RecipientStatus.SKIPPED
                    },
                )
            },
        )

    @Test
    fun `a partly delivered send names the friends who need to update, once`() {
        val seen = mutableMapOf<String, String>()
        val sent = job("j1", OutboxStatus.Sent, delivered = setOf("a"))

        assertEquals(listOf(SendNotice.NeedsUpdate(listOf("Sam"))), SendNotice.diff(seen, first = true, listOf(sent), names::get))
        assertEquals(emptyList<SendNotice>(), SendNotice.diff(seen, first = false, listOf(sent), names::get))
    }

    @Test
    fun `a fully delivered send says nothing`() {
        val sent = job("j1", OutboxStatus.Sent, delivered = setOf("a", "b"))

        assertEquals(emptyList<SendNotice>(), SendNotice.diff(mutableMapOf(), first = false, listOf(sent), names::get))
    }

    @Test
    fun `sends that pause or fail are announced when they change, not when already stopped at start`() {
        val seen = mutableMapOf<String, String>()
        val paused = OutboxStatus.Blocked("offline", FailureReason.OFFLINE)
        assertEquals(emptyList<SendNotice>(), SendNotice.diff(seen, first = true, listOf(job("j1", paused)), names::get))

        val sending = OutboxStatus.Sending(null)
        SendNotice.diff(seen, first = false, listOf(job("j1", sending), job("j2", sending)), names::get)
        val failed = OutboxStatus.Failed("no keys", FailureReason.RECIPIENT_UPDATE_REQUIRED)

        assertEquals(
            listOf(
                SendNotice.Stopped(FailureReason.OFFLINE, paused = true, names = emptyList()),
                SendNotice.Stopped(FailureReason.RECIPIENT_UPDATE_REQUIRED, paused = false, names = listOf("Avery", "Sam")),
            ),
            SendNotice.diff(seen, first = false, listOf(job("j1", paused), job("j2", failed)), names::get),
        )
    }
}
