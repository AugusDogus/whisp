package whisp.chat.feature.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import whisp.chat.core.AuthProvider
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.AuthCallbacks
import whisp.chat.data.CoreOutcome
import whisp.chat.data.UiError

sealed interface SignInProblem {
    data class Core(val error: UiError) : SignInProblem

    data object NoBrowser : SignInProblem
}

sealed interface SignInUiState {
    /** Ready to start; [problem] explains why the last attempt stopped. */
    data class Idle(val problem: SignInProblem? = null) : SignInUiState

    data object Starting : SignInUiState

    /** The Custom Tab is open; waiting for the `whisp://` redirect. */
    data object WaitingForBrowser : SignInUiState

    /** The redirect arrived; Rust is exchanging it for a session. */
    data object Finishing : SignInUiState
}

class SignInViewModel(
    private val core: WhispCoreInterface,
    private val callbacks: AuthCallbacks,
) : ViewModel() {
    private val _state = MutableStateFlow<SignInUiState>(SignInUiState.Idle())
    val state: StateFlow<SignInUiState> = _state.asStateFlow()

    private val _authorizeUrls = Channel<String>(Channel.BUFFERED)

    /** One-shot: open each URL in a Custom Tab. */
    val authorizeUrls: Flow<String> = _authorizeUrls.receiveAsFlow()

    private var abandonCheck: Job? = null

    init {
        viewModelScope.launch { callbacks.callbacks.collect(::complete) }
    }

    fun signIn() {
        if (_state.value !is SignInUiState.Idle) return
        _state.value = SignInUiState.Starting
        viewModelScope.launch {
            _state.value = when (val outcome = CoreOutcome.action("beginSignIn") { core.beginSignIn(AuthProvider.DISCORD) }) {
                is CoreOutcome.Success -> {
                    callbacks.arm()
                    _authorizeUrls.send(outcome.value.authorizeUrl)
                    SignInUiState.WaitingForBrowser
                }
                is CoreOutcome.Failure -> SignInUiState.Idle(SignInProblem.Core(outcome.error))
            }
        }
    }

    fun onBrowserUnavailable() {
        callbacks.disarm()
        _state.value = SignInUiState.Idle(SignInProblem.NoBrowser)
    }

    /**
     * The activity resumed. If the browser closed without redirecting (the user
     * backed out), return to idle. The redirect, when there is one, is delivered
     * before `onResume`, so a short grace period is enough.
     */
    fun onResumed() {
        if (_state.value != SignInUiState.WaitingForBrowser) return
        abandonCheck?.cancel()
        abandonCheck = viewModelScope.launch {
            delay(ABANDON_GRACE_MS)
            if (_state.value == SignInUiState.WaitingForBrowser) stopWaiting()
        }
    }

    fun cancel() {
        abandonCheck?.cancel()
        if (_state.value == SignInUiState.WaitingForBrowser) stopWaiting()
    }

    private fun stopWaiting() {
        callbacks.disarm()
        _state.value = SignInUiState.Idle()
    }

    override fun onCleared() {
        if (_state.value == SignInUiState.WaitingForBrowser) callbacks.disarm()
    }

    /** Only forwards the redirect of the Custom Tab this view model opened (see [AuthCallbacks]). */
    private suspend fun complete(callbackUrl: String) {
        if (_state.value != SignInUiState.WaitingForBrowser) return
        abandonCheck?.cancel()
        _state.value = SignInUiState.Finishing
        when (val outcome = CoreOutcome.action("completeSignIn") { core.completeSignIn(callbackUrl) }) {
            // The session listener switches the app to the signed-in graph.
            is CoreOutcome.Success -> Unit
            is CoreOutcome.Failure -> _state.value = SignInUiState.Idle(SignInProblem.Core(outcome.error))
        }
    }

    private companion object {
        const val ABANDON_GRACE_MS = 1_000L
    }
}
