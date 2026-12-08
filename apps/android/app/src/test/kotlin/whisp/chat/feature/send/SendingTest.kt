package whisp.chat.feature.send

import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import whisp.chat.core.FailureReason
import whisp.chat.core.MediaKind
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxStatus
import whisp.chat.core.SafetyStatus
import whisp.chat.feature.profile.ProfileViewModel
import whisp.chat.testing.FakeCore
import whisp.chat.testing.MainDispatcherRule
import java.time.Instant

class SendingTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val now = Instant.parse("2026-12-05T12:00:00Z")
    private val scheduled = mutableListOf<Pair<String, SendStart>>()
    private val core = FakeCore().apply {
        onSafetyStatus = { SafetyStatus.Allowed }
        onDiscordProfile = { throw whisp.chat.core.CoreException.Network("offline") }
    }

    private fun job(id: String, status: OutboxStatus) = OutboxItem(id, MediaKind.PHOTO, listOf("u1"), now, status)

    @Test
    fun `the summary counts what still needs the person, not what was sent`() {
        val summary = OutboxSummary.of(
            listOf(
                job("a", OutboxStatus.Sending(null)),
                job("b", OutboxStatus.Sending("timeout", FailureReason.OFFLINE)),
                job("c", OutboxStatus.Blocked("offline", FailureReason.OFFLINE)),
                job("d", OutboxStatus.Sent),
                job("e", OutboxStatus.Failed("expired", FailureReason.EXPIRED)),
            ),
        )
        assertEquals(OutboxSummary(sending = 2, paused = 1, failed = 1), summary)
        assertTrue(OutboxSummary.of(listOf(job("d", OutboxStatus.Sent))).settled)
    }

    @Test
    fun `profile follows the outbox, and has no summary while it is empty`() = runTest(main.dispatcher) {
        val vm = ProfileViewModel(core, "me")
        advanceUntilIdle()
        core.publishOutbox(emptyList())
        advanceUntilIdle()
        assertEquals(null, vm.state.value.outbox)

        core.publishOutbox(listOf(job("a", OutboxStatus.Sending(null)), job("b", OutboxStatus.Blocked("x", FailureReason.OFFLINE))))
        advanceUntilIdle()
        assertEquals(OutboxSummary(sending = 1, paused = 1, failed = 0), vm.state.value.outbox)
    }

    @Test
    fun `retry resumes a paused send and dismiss clears a finished one`() = runTest(main.dispatcher) {
        val vm = SendingViewModel(core) { id, start -> scheduled += id to start }
        advanceUntilIdle()
        core.publishOutbox(listOf(job("p", OutboxStatus.Blocked("x", FailureReason.OFFLINE)), job("s", OutboxStatus.Sent)))
        advanceUntilIdle()
        assertEquals(listOf("p", "s"), vm.state.value.items.map { it.jobId })

        vm.retry("p")
        vm.dismiss("s")
        advanceUntilIdle()

        assertEquals(listOf("retrySend:p", "dismissSend:s"), core.calls.filter { it.startsWith("retrySend") || it.startsWith("dismissSend") })
        assertEquals(listOf("p" to SendStart.Retry), scheduled)
    }
}
