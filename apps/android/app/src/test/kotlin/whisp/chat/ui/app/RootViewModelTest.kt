package whisp.chat.ui.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import whisp.chat.core.SessionState
import whisp.chat.data.StartupState
import whisp.chat.data.UiError
import whisp.chat.testing.FakeCore
import whisp.chat.testing.MainDispatcherRule

class RootViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    @Test
    fun `a failed startup can sign out instead of retrying`() = runTest(main.dispatcher) {
        val core = FakeCore().apply { session = SessionState.Unknown }
        val vm = RootViewModel(core, MutableStateFlow(StartupState.Failed(UiError.Offline)))
        advanceUntilIdle()
        assertEquals(AppState.StartupFailed(UiError.Offline), vm.state.value)

        vm.signOut()
        advanceUntilIdle()

        assertEquals(listOf("signOut"), core.calls.filter { it == "signOut" })
    }
}
