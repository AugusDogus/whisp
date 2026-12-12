package whisp.chat.feature.send

import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import whisp.chat.core.FailureReason
import whisp.chat.core.MediaKind
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxStatus
import whisp.chat.core.RecipientDelivery
import whisp.chat.core.RecipientStatus
import whisp.chat.testing.FakeCore
import java.time.Instant

class SentJobJanitorTest {
    @Test
    fun `sent jobs are dismissed after the friend rows refresh, other jobs stay`() = runTest {
        val core = FakeCore().apply { onFriends = { calls += "friends"; emptyList() } }
        val scope = kotlinx.coroutines.CoroutineScope(coroutineContext + kotlinx.coroutines.Job())
        SentJobJanitor(core).start(scope)
        advanceUntilIdle()
        val now = Instant.parse("2026-12-05T12:00:00Z")

        core.publishOutbox(
            listOf(
                OutboxItem("j1", MediaKind.PHOTO, listOf("a"), now, OutboxStatus.Sent),
                OutboxItem("j2", MediaKind.PHOTO, listOf("a"), now, OutboxStatus.Sending(null)),
                OutboxItem("j3", MediaKind.PHOTO, listOf("a"), now, OutboxStatus.Failed("expired", FailureReason.EXPIRED)),
            ),
        )
        advanceUntilIdle()

        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        assertEquals(listOf("friends", "dismissSend:j1"), core.calls)
    }

    @Test
    fun `a send that skipped friends stays a minute so their rows show it, then goes`() = runTest {
        val core = FakeCore().apply { onFriends = { calls += "friends"; emptyList() } }
        val scope = kotlinx.coroutines.CoroutineScope(coroutineContext + kotlinx.coroutines.Job())
        SentJobJanitor(core).start(scope)
        advanceUntilIdle()
        val now = Instant.parse("2026-12-05T12:00:00Z")
        val partial = OutboxItem(
            "j1", MediaKind.PHOTO, listOf("a", "b"), now, OutboxStatus.Sent,
            recipients = listOf(RecipientDelivery("a", RecipientStatus.DELIVERED), RecipientDelivery("b", RecipientStatus.SKIPPED)),
        )

        core.publishOutbox(listOf(partial))
        core.publishOutbox(listOf(partial))
        advanceTimeBy(59_000)
        runCurrent()
        assertEquals(emptyList<String>(), core.calls)

        advanceTimeBy(2_000)
        runCurrent()
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        assertEquals(listOf("friends", "dismissSend:j1"), core.calls)
    }
}
