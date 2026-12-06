package whisp.chat.feature.viewer

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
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

        vm.onDisplayed()
        vm.onDisplayed()
        advanceUntilIdle()
        assertEquals(listOf("openWhisp:d1", "acknowledgeViewed:d1"), core.calls)
    }

    @Test
    fun `advancing releases the current whisp and opens the next`() = runTest(main.dispatcher) {
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()
        vm.onDisplayed()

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
}
