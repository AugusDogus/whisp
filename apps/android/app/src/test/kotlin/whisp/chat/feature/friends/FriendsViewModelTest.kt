package whisp.chat.feature.friends

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import whisp.chat.core.ConversationEncryption
import whisp.chat.core.ConversationTarget
import whisp.chat.core.CoreException
import whisp.chat.core.FailureReason
import whisp.chat.core.Friend
import whisp.chat.core.FriendRequest
import whisp.chat.core.InboxItem
import whisp.chat.core.MediaKind
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxStatus
import whisp.chat.data.UiError
import whisp.chat.feature.send.SendStart
import whisp.chat.testing.FakeCore
import whisp.chat.testing.MainDispatcherRule
import java.time.Duration
import java.time.Instant

class FriendsViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val now = Instant.parse("2026-12-05T12:00:00Z")
    private val scheduled = mutableListOf<Pair<String, SendStart>>()
    private val core = FakeCore().apply {
        onRefreshInbox = { emptyList() }
        onGroups = { emptyList() }
        onFriendRequests = { emptyList() }
        onOutbox = { emptyList() }
    }

    private fun viewModel() = FriendsViewModel(core) { id, start -> scheduled += id to start }

    private fun item(id: String, sender: String, minutesAgo: Long) =
        InboxItem(id, "m-$id", sender, null, now.minus(Duration.ofMinutes(minutesAgo)), MediaKind.PHOTO)

    @Test
    fun `snapshots from every channel land in the state`() = runTest(main.dispatcher) {
        val vm = viewModel()
        advanceUntilIdle()

        core.publishFriends(listOf(Friend("a", "Avery", null, 3u)))
        core.publishInbox(listOf(item("d1", "a", 1)))
        core.publishRequests(listOf(FriendRequest("r1", "z", "Zoe"), FriendRequest("r2", "y", "Yan")))
        advanceUntilIdle()

        val state = vm.state.value
        assertEquals(listOf("a"), state.friends.map { it.id })
        assertEquals(listOf("d1"), state.inbox.map { it.deliveryId })
        assertEquals(2, state.requestCount)
        assertFalse(state.loading)
    }

    @Test
    fun `a friend's unread whisps open oldest first`() = runTest(main.dispatcher) {
        val vm = viewModel()
        advanceUntilIdle()
        core.publishInbox(listOf(item("new", "a", 1), item("other", "b", 2), item("old", "a", 30)))
        advanceUntilIdle()

        assertEquals(listOf("old", "new"), vm.state.value.unreadFrom("a").map { it.deliveryId })
    }

    @Test
    fun `only stopped sends need attention`() = runTest(main.dispatcher) {
        val vm = viewModel()
        advanceUntilIdle()
        core.publishOutbox(
            listOf(
                OutboxItem("j1", MediaKind.PHOTO, listOf("a"), now, OutboxStatus.Sending(null)),
                OutboxItem("j2", MediaKind.PHOTO, listOf("a"), now, OutboxStatus.Blocked("keys", FailureReason.RECIPIENT_UPDATE_REQUIRED)),
                OutboxItem("j3", MediaKind.VIDEO, listOf("a"), now, OutboxStatus.Failed("expired", FailureReason.EXPIRED)),
                OutboxItem("j4", MediaKind.PHOTO, listOf("a"), now, OutboxStatus.Sent),
            ),
        )
        advanceUntilIdle()

        assertEquals(listOf("j2", "j3"), vm.state.value.needsAttention.map { it.jobId })
    }

    @Test
    fun `search filters friends and groups by name`() = runTest(main.dispatcher) {
        val vm = viewModel()
        advanceUntilIdle()
        core.publishFriends(listOf(Friend("a", "Avery", null, 0u), Friend("r", "Riley", null, 0u)))
        advanceUntilIdle()

        vm.setQuery(" ril ")

        assertEquals(listOf("r"), vm.state.value.visibleFriends.map { it.id })
    }

    @Test
    fun `a failed refresh keeps the lists and reports why`() = runTest(main.dispatcher) {
        core.onGroups = { throw whisp.chat.core.CoreException.Network("offline") }
        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(UiError.Offline, vm.state.value.error)
        assertEquals(Refresh.None, vm.state.value.refresh)
    }

    @Test
    fun `coming back refreshes without the pull spinner, which only a pull shows`() = runTest(main.dispatcher) {
        // Seen on device: back from the viewer, the pull spinner dropped in over the search field.
        val vm = viewModel()
        advanceUntilIdle()
        val inbox = CompletableDeferred<List<InboxItem>>()
        core.onRefreshInbox = { inbox.await() }

        vm.refresh()
        runCurrent()
        assertEquals(Refresh.Quiet, vm.state.value.refresh)
        assertFalse(vm.state.value.showsPullSpinner)

        // A pull during that refresh waits on it, with the spinner.
        vm.pullToRefresh()
        runCurrent()
        assertTrue(vm.state.value.showsPullSpinner)

        inbox.complete(emptyList())
        advanceUntilIdle()
        assertEquals(Refresh.None, vm.state.value.refresh)
        assertFalse(vm.state.value.showsPullSpinner)
    }

    @Test
    fun `removing a friend calls the core and confirms`() = runTest(main.dispatcher) {
        core.onRemoveFriend = {}
        val vm = viewModel()
        advanceUntilIdle()

        vm.removeFriend(Friend("a", "Avery", null, 0u))
        advanceUntilIdle()

        assertTrue("removeFriend:a" in core.calls)
        assertEquals(FriendsMessage.Removed("Avery"), vm.messages.first())
    }

    @Test
    fun `retrying a send replaces its worker`() = runTest(main.dispatcher) {
        val vm = viewModel()
        advanceUntilIdle()

        vm.retrySend("j2")
        advanceUntilIdle()

        assertEquals(listOf("j2" to SendStart.Retry), scheduled)
    }

    @Test
    fun `the friend menu learns the conversation's protection, or nothing when it can't`() = runTest(main.dispatcher) {
        core.onConversationEncryption = { target ->
            if (target == ConversationTarget.Direct("a")) ConversationEncryption.PostQuantum else throw CoreException.Network("offline")
        }
        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(ConversationEncryption.PostQuantum, vm.encryptionWith("a"))
        assertNull(vm.encryptionWith("b"))
    }

    @Test
    fun `tapping a friend's paused send retries every paused direct send to them`() = runTest(main.dispatcher) {
        val vm = viewModel()
        advanceUntilIdle()
        val blocked = OutboxStatus.Blocked("offline", FailureReason.OFFLINE)
        core.publishOutbox(
            listOf(
                OutboxItem("j1", MediaKind.PHOTO, listOf("a", "b"), now, blocked),
                OutboxItem("j2", MediaKind.PHOTO, listOf("b"), now, blocked),
                OutboxItem("j3", MediaKind.PHOTO, emptyList(), now, blocked, groupId = "g1"),
                OutboxItem("j4", MediaKind.PHOTO, listOf("a"), now, OutboxStatus.Failed("expired", FailureReason.EXPIRED)),
                OutboxItem("j5", MediaKind.VIDEO, listOf("a"), now, blocked),
            ),
        )
        advanceUntilIdle()

        vm.retryFriend("a")
        advanceUntilIdle()

        assertEquals(listOf("retrySend:j1", "retrySend:j5"), core.calls.filter { it.startsWith("retrySend") })
        assertEquals(listOf("j1" to SendStart.Retry, "j5" to SendStart.Retry), scheduled)
    }

    @Test
    fun `the hourglass shows only with under four hours left on an unsafe streak`() {
        fun friend(expiresInHours: Long?, both: Boolean = false, streak: UInt = 5u) = Friend(
            "a", "Avery", null, streak,
            streakExpiresAt = expiresInHours?.let { now.plus(Duration.ofHours(it)) },
            bothSentToday = both,
        )
        assertTrue(friend(3).streakAtRisk(now))
        assertFalse(friend(5).streakAtRisk(now))
        assertFalse(friend(3, both = true).streakAtRisk(now))
        assertFalse(friend(null).streakAtRisk(now))
        assertFalse(friend(3, streak = 0u).streakAtRisk(now))
        assertNull(friend(null).streakHoursLeft(now))
        assertEquals(3L, friend(3).streakHoursLeft(now))
    }
}
