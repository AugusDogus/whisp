package whisp.chat.feature.camera

import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import whisp.chat.core.Friend
import whisp.chat.core.MediaKind
import whisp.chat.core.SendRequest
import whisp.chat.data.UiError
import whisp.chat.feature.send.FriendsState
import whisp.chat.feature.send.SendStart
import whisp.chat.feature.send.SendStatus
import whisp.chat.testing.FakeCore
import whisp.chat.testing.MainDispatcherRule

class CameraViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    @get:Rule
    val folder = TemporaryFolder()

    private val core = FakeCore()
    private val scheduled = mutableListOf<Pair<String, SendStart>>()
    private val captures by lazy { CaptureStore(folder.newFolder("captures")) }

    private fun viewModel() = CameraViewModel(core, captures, { id, start -> scheduled += id to start })

    private fun CameraViewModel.review() = stage.value as CaptureStage.Review

    @Test
    fun `capturing loads friends, sorted by streak`() = runTest(main.dispatcher) {
        core.onFriends = { listOf(Friend("a", "Avery", null, 1u), Friend("r", "Riley", null, 9u)) }
        val vm = viewModel()
        val photo = vm.newCaptureFile().apply { writeText("jpeg") }

        vm.onCaptured(photo)
        advanceUntilIdle()

        val friends = vm.review().picker.friends as FriendsState.Loaded
        assertEquals(listOf("r", "a"), friends.friends.map { it.id })
    }

    @Test
    fun `sending enqueues a durable job, schedules it and drops the capture`() = runTest(main.dispatcher) {
        var request: SendRequest? = null
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u)) }
        core.onEnqueueSend = { request = it; "job-1" }
        val vm = viewModel()
        val photo = vm.newCaptureFile().apply { writeText("jpeg") }
        vm.onCaptured(photo)
        advanceUntilIdle()

        vm.toggle("a")
        vm.send()
        advanceUntilIdle()

        assertEquals(SendRequest(photo.absolutePath, MediaKind.PHOTO, listOf("a")), request)
        assertEquals(listOf("job-1" to SendStart.New), scheduled)
        assertFalse(photo.exists())
        assertEquals(CaptureStage.Viewfinder, vm.stage.value)
    }

    @Test
    fun `a failed enqueue keeps the photo and the selection`() = runTest(main.dispatcher) {
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u)) }
        val vm = viewModel()
        val photo = vm.newCaptureFile().apply { writeText("jpeg") }
        vm.onCaptured(photo)
        advanceUntilIdle()

        vm.toggle("a")
        vm.send()
        advanceUntilIdle()

        val picker = vm.review().picker
        assertEquals(SendStatus.Failed(UiError.NotAvailableYet), picker.send)
        assertEquals(listOf("a"), picker.selectedIds)
        assertTrue(photo.exists())
        assertTrue(scheduled.isEmpty())
    }

    @Test
    fun `discarding deletes the capture`() = runTest(main.dispatcher) {
        val vm = viewModel()
        val photo = vm.newCaptureFile().apply { writeText("jpeg") }
        vm.onCaptured(photo)

        vm.discard()

        assertFalse(photo.exists())
        assertEquals(CaptureStage.Viewfinder, vm.stage.value)
    }

    @Test
    fun `search filters by name without losing the selection`() = runTest(main.dispatcher) {
        core.onFriends = { listOf(Friend("a", "Avery", null, 0u), Friend("r", "Riley", null, 0u)) }
        val vm = viewModel()
        vm.onCaptured(vm.newCaptureFile())
        advanceUntilIdle()

        vm.toggle("a")
        vm.setQuery("ril")

        val picker = vm.review().picker
        assertEquals(listOf("r"), picker.visibleFriends.map { it.id })
        assertEquals(listOf("a"), picker.selectedFriends.map { it.id })
    }
}
