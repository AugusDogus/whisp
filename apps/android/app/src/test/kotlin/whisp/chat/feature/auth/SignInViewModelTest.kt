package whisp.chat.feature.auth

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import whisp.chat.core.Account
import whisp.chat.core.CoreException
import whisp.chat.core.SignInRequest
import whisp.chat.data.AuthCallbacks
import whisp.chat.data.UiError
import whisp.chat.testing.FakeCore
import whisp.chat.testing.MainDispatcherRule

class SignInViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val core = FakeCore()
    private val callbacks = AuthCallbacks("whisp")

    private fun completions() = core.calls.filter { it.startsWith("completeSignIn:") }

    @Test
    fun `an unimplemented core reports not available and stays retryable`() = runTest(main.dispatcher) {
        val viewModel = SignInViewModel(core, callbacks)

        viewModel.signIn()
        advanceUntilIdle()

        assertEquals(SignInUiState.Idle(SignInProblem.Core(UiError.NotAvailableYet)), viewModel.state.value)
    }

    @Test
    fun `opens the authorize url, then completes with the redirect`() = runTest(main.dispatcher) {
        core.onBeginSignIn = { SignInRequest("https://dev.invalid/api/auth/expo-authorization-proxy", "whisp") }
        core.onCompleteSignIn = { Account("u1", "Avery", null, null) }
        val viewModel = SignInViewModel(core, callbacks)

        viewModel.signIn()
        val url = viewModel.authorizeUrls.first()
        assertEquals("https://dev.invalid/api/auth/expo-authorization-proxy", url)
        assertEquals(SignInUiState.WaitingForBrowser, viewModel.state.value)

        assertTrue(callbacks.offer("whisp", "whisp://?cookie=abc"))
        advanceUntilIdle()

        assertEquals("completeSignIn:whisp://?cookie=abc", core.calls.last())
        assertEquals(SignInUiState.Finishing, viewModel.state.value)
    }

    @Test
    fun `returning from the browser without a redirect resets`() = runTest(main.dispatcher) {
        core.onBeginSignIn = { SignInRequest("https://dev.invalid/authorize", "whisp") }
        val viewModel = SignInViewModel(core, callbacks)
        viewModel.signIn()
        viewModel.authorizeUrls.first()

        viewModel.onResumed()
        advanceUntilIdle()

        assertEquals(SignInUiState.Idle(), viewModel.state.value)
    }

    @Test
    fun `a rejected callback surfaces the failure`() = runTest(main.dispatcher) {
        core.onBeginSignIn = { SignInRequest("https://dev.invalid/authorize", "whisp") }
        core.onCompleteSignIn = { throw CoreException.Network("offline") }
        val viewModel = SignInViewModel(core, callbacks)
        viewModel.signIn()
        viewModel.authorizeUrls.first()

        callbacks.offer("whisp", "whisp://?error=access_denied")
        advanceUntilIdle()

        assertEquals(SignInUiState.Idle(SignInProblem.Core(UiError.Offline)), viewModel.state.value)
    }

    @Test
    fun `a callback with no sign-in pending is ignored`() = runTest(main.dispatcher) {
        core.onCompleteSignIn = { Account("attacker", "Mallory", null, null) }
        val viewModel = SignInViewModel(core, callbacks)
        advanceUntilIdle()

        assertFalse(callbacks.offer("whisp", "whisp://x?cookie=attacker"))
        advanceUntilIdle()

        assertEquals(emptyList<String>(), completions())
        assertEquals(SignInUiState.Idle(), viewModel.state.value)
    }

    @Test
    fun `a callback after cancelling is ignored`() = runTest(main.dispatcher) {
        core.onBeginSignIn = { SignInRequest("https://dev.invalid/authorize", "whisp") }
        core.onCompleteSignIn = { Account("attacker", "Mallory", null, null) }
        val viewModel = SignInViewModel(core, callbacks)
        viewModel.signIn()
        viewModel.authorizeUrls.first()

        viewModel.cancel()
        assertFalse(callbacks.offer("whisp", "whisp://x?cookie=attacker"))
        advanceUntilIdle()

        assertEquals(emptyList<String>(), completions())
        assertEquals(SignInUiState.Idle(), viewModel.state.value)
    }

    @Test
    fun `a callback after backing out of the browser is ignored`() = runTest(main.dispatcher) {
        core.onBeginSignIn = { SignInRequest("https://dev.invalid/authorize", "whisp") }
        core.onCompleteSignIn = { Account("attacker", "Mallory", null, null) }
        val viewModel = SignInViewModel(core, callbacks)
        viewModel.signIn()
        viewModel.authorizeUrls.first()
        viewModel.onResumed()
        advanceUntilIdle()

        assertFalse(callbacks.offer("whisp", "whisp://x?cookie=attacker"))
        advanceUntilIdle()

        assertEquals(emptyList<String>(), completions())
    }

    @Test
    fun `only the first callback of a sign-in is forwarded`() = runTest(main.dispatcher) {
        core.onBeginSignIn = { SignInRequest("https://dev.invalid/authorize", "whisp") }
        core.onCompleteSignIn = { Account("u1", "Avery", null, null) }
        val viewModel = SignInViewModel(core, callbacks)
        viewModel.signIn()
        viewModel.authorizeUrls.first()

        assertTrue(callbacks.offer("whisp", "whisp://?cookie=abc"))
        assertFalse(callbacks.offer("whisp", "whisp://x?cookie=attacker"))
        advanceUntilIdle()

        assertEquals(listOf("completeSignIn:whisp://?cookie=abc"), completions())
    }

    @Test
    fun `other schemes are not callbacks`() {
        callbacks.arm()

        assertFalse(callbacks.offer("https", "https://whisp.invalid/?cookie=abc"))
    }
}
