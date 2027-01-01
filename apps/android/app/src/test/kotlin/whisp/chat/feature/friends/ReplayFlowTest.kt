package whisp.chat.feature.friends

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import whisp.chat.core.MediaKind
import whisp.chat.core.NotificationPreferences
import whisp.chat.core.OpenedWhisp
import whisp.chat.core.ReplayableFriend
import whisp.chat.feature.profile.ProfileViewModel
import whisp.chat.feature.send.SendScheduling
import whisp.chat.feature.send.SendStart
import whisp.chat.feature.viewer.ViewerUiState
import whisp.chat.feature.viewer.ViewerViewModel
import whisp.chat.testing.FakeCore
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class ReplayFlowTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `replay viewer opens batch via openReplay, advances through all items, and releases without acknowledging`() = runTest(dispatcher) {
        val core = FakeCore().apply {
            onOpenReplay = { senderId ->
                assertEquals("hazel", senderId)
                listOf(
                    OpenedWhisp("d1", "m1", "hazel", MediaKind.PHOTO, "/tmp/r1.jpg"),
                    OpenedWhisp("d2", "m2", "hazel", MediaKind.PHOTO, "/tmp/r2.jpg"),
                )
            }
            onRelease = {}
        }

        val vm = ViewerViewModel(core, listOf("replay-0", "replay-1"), this, replaySenderId = "hazel")
        advanceUntilIdle()

        val first = vm.state.value as ViewerUiState.Showing
        assertEquals("d1", first.whisp.deliveryId)
        assertEquals(0, first.position.index)
        assertEquals(2, first.position.count)
        assertEquals("d2", vm.upNext.value?.deliveryId)

        vm.onDisplayed("d1")
        vm.next()
        advanceUntilIdle()

        val second = vm.state.value as ViewerUiState.Showing
        assertEquals("d2", second.whisp.deliveryId)
        assertEquals(1, second.position.index)
        assertTrue("releaseWhisp:d1" in core.calls)
        assertFalse(core.calls.any { it.startsWith("confirmUnviewed") || it.startsWith("acknowledgeViewed") })

        vm.onDisplayed("d2")
        vm.next()
        advanceUntilIdle()

        assertEquals(ViewerUiState.Closed, vm.state.value)
        assertTrue("releaseWhisp:d2" in core.calls)
    }

    @Test
    fun `friends view model reflects replay snapshots and arms replays`() = runTest(dispatcher) {
        val core = FakeCore().apply {
            onRefreshInbox = { emptyList() }
            onGroups = { emptyList() }
            onFriendRequests = { emptyList() }
            onOutbox = { emptyList() }
        }
        val vm = FriendsViewModel(
            core = core,
            sends = object : SendScheduling {
                override fun enqueue(jobId: String, start: SendStart) = Unit
            },
        )
        advanceUntilIdle()

        val now = Instant.parse("2026-12-31T00:00:00Z")
        val batch = ReplayableFriend("hazel", 2u, MediaKind.PHOTO, now, now.plusSeconds(120), loaded = false)
        core.publishReplays(listOf(batch))
        advanceUntilIdle()

        assertEquals(batch, vm.state.value.replays["hazel"])

        vm.armReplay("hazel")
        advanceUntilIdle()
        assertTrue("armReplay:hazel" in core.calls)
    }

    @Test
    fun `profile view model loads and updates allowReplays`() = runTest(dispatcher) {
        var saved = NotificationPreferences(messages = true, friendActivity = false, allowReplays = true)
        val core = FakeCore().apply {
            onNotificationPreferences = { saved }
            onSetNotificationPreferences = { saved = it }
        }

        val vm = ProfileViewModel(core, "me")
        advanceUntilIdle()
        assertTrue(vm.state.value.allowReplays)

        vm.setAllowReplays(false)
        advanceUntilIdle()
        assertFalse(vm.state.value.allowReplays)
        assertFalse(saved.allowReplays)
        assertTrue(saved.messages)
        assertFalse(saved.friendActivity)
    }
}
