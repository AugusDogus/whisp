package whisp.chat.feature.viewer

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import whisp.chat.core.CoreException
import whisp.chat.core.MediaKind
import whisp.chat.core.OpenedWhisp
import whisp.chat.data.UiError
import whisp.chat.testing.FakeCore
import whisp.chat.testing.MainDispatcherRule

class ViewerViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val core = FakeCore().apply {
        onOpenWhisp = { id -> OpenedWhisp(id, "m-$id", "u1", MediaKind.PHOTO, "/$id.jpg") }
        onAcknowledge = {}
        onRelease = {}
    }

    private fun TestScope.viewModel(vararg ids: String) =
        ViewerViewModel(core, ids.toList(), applicationScope = this)

    @Test
    fun `opens the first whisp and acknowledges it only once displayed`() = runTest(main.dispatcher) {
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()

        val showing = vm.state.value as ViewerUiState.Showing
        assertEquals("d1", showing.whisp.deliveryId)
        assertEquals(ViewerPosition(index = 0, count = 2), showing.position)
        assertEquals(listOf("openWhisp:d1"), core.calls)

        vm.onDisplayed("d1")
        vm.onDisplayed("d1")
        advanceUntilIdle()
        assertEquals(listOf("openWhisp:d1", "acknowledgeViewed:d1"), core.calls)
    }

    @Test
    fun `advancing releases the current whisp and opens the next`() = runTest(main.dispatcher) {
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()
        vm.onDisplayed("d1")

        vm.next()
        advanceUntilIdle()

        val showing = vm.state.value as ViewerUiState.Showing
        assertEquals("d2", showing.whisp.deliveryId)
        assertEquals(1, showing.position.index)
        assertEquals(listOf("openWhisp:d1", "acknowledgeViewed:d1", "releaseWhisp:d1", "openWhisp:d2"), core.calls)
    }

    @Test
    fun `advancing past the last whisp closes and releases it once`() = runTest(main.dispatcher) {
        val vm = viewModel("d1")
        advanceUntilIdle()

        vm.next()
        vm.close()
        advanceUntilIdle()

        assertEquals(ViewerUiState.Closed, vm.state.value)
        assertEquals(1, core.calls.count { it == "releaseWhisp:d1" })
    }

    @Test
    fun `tapping past a drawn whisp before its fade-in finished still acknowledges it`() = runTest(main.dispatcher) {
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()
        vm.onDrawn("d1")

        vm.next()
        advanceUntilIdle()

        assertEquals(listOf("openWhisp:d1", "acknowledgeViewed:d1", "releaseWhisp:d1", "openWhisp:d2"), core.calls)
    }

    @Test
    fun `closing a drawn whisp before its fade-in finished still acknowledges it`() = runTest(main.dispatcher) {
        val vm = viewModel("d1")
        advanceUntilIdle()
        vm.onDrawn("d1")

        vm.close()
        vm.onDisplayed("d1")
        advanceUntilIdle()

        assertEquals(listOf("openWhisp:d1", "acknowledgeViewed:d1", "releaseWhisp:d1"), core.calls)
    }

    @Test
    fun `skipping a whisp that was never drawn does not acknowledge it`() = runTest(main.dispatcher) {
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()

        vm.next()
        advanceUntilIdle()

        assertEquals(listOf("openWhisp:d1", "releaseWhisp:d1", "openWhisp:d2"), core.calls)
    }

    @Test
    fun `a late display callback from the previous whisp does not acknowledge the current one`() =
        runTest(main.dispatcher) {
            val vm = viewModel("d1", "d2")
            advanceUntilIdle()
            vm.next()
            advanceUntilIdle()

            vm.onDisplayed("d1")
            advanceUntilIdle()

            assertEquals(0, core.calls.count { it.startsWith("acknowledgeViewed") })
        }

    @Test
    fun `a failed whisp can be skipped to the next one`() = runTest(main.dispatcher) {
        core.onOpenWhisp = { id ->
            if (id == "d1") throw CoreException.Network("offline")
            OpenedWhisp(id, "m-$id", "u1", MediaKind.VIDEO, "/$id.mp4", durationMs = 4_000uL)
        }
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()
        assertEquals(UiError.Offline, (vm.state.value as ViewerUiState.Failed).error)

        vm.next()
        advanceUntilIdle()

        assertEquals("d2", (vm.state.value as ViewerUiState.Showing).whisp.deliveryId)
        assertEquals(1, core.calls.count { it == "releaseWhisp:d1" })
    }

    @Test
    fun `closing while decrypting releases what was opened`() = runTest(main.dispatcher) {
        val vm = viewModel("d1")
        vm.close()
        advanceUntilIdle()

        assertEquals(ViewerUiState.Closed, vm.state.value)
        assertEquals(listOf("openWhisp:d1", "releaseWhisp:d1"), core.calls.filter { it.endsWith("d1") }.distinct())
    }

    @Test
    fun `a whisp that finishes decrypting after the viewer is cleared is still released`() = runTest(main.dispatcher) {
        // The core keeps decrypting (spawn_blocking) even if the caller is cancelled,
        // so the open must complete and the plaintext it wrote must be released.
        val decrypted = CompletableDeferred<Unit>()
        var openFinished = false
        val releasedAfterOpen = mutableListOf<String>()
        core.onOpenWhisp = { id ->
            decrypted.await()
            openFinished = true
            OpenedWhisp(id, "m-$id", "u1", MediaKind.PHOTO, "/$id.jpg")
        }
        core.onRelease = { id -> if (openFinished) releasedAfterOpen += id }
        val store = ViewModelStore()
        ViewModelProvider(
            store,
            viewModelFactory { initializer { ViewerViewModel(core, listOf("d1"), applicationScope = this@runTest) } },
        )[ViewerViewModel::class.java]
        runCurrent()

        store.clear()
        decrypted.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("d1"), releasedAfterOpen)
    }
}
