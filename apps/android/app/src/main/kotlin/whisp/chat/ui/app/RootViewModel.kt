package whisp.chat.ui.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import whisp.chat.data.CoreOutcome
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import whisp.chat.core.Account
import whisp.chat.core.SessionState
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.StartupState
import whisp.chat.data.UiError
import whisp.chat.data.sessionStates

sealed interface AppState {
    data object Loading : AppState

    data class StartupFailed(val error: UiError) : AppState

    data object SignedOut : AppState

    data class SignedIn(val account: Account) : AppState
}

class RootViewModel(private val core: WhispCoreInterface, startup: StateFlow<StartupState>) : ViewModel() {
    private val _signOutError = MutableStateFlow<UiError?>(null)

    /** Why "Sign out" on a failed startup did not work, until the next try. */
    val signOutError: StateFlow<UiError?> = _signOutError.asStateFlow()

    /** "Sign out" when whisp couldn't start: the session listener then shows sign-in. */
    fun signOut() {
        _signOutError.value = null
        viewModelScope.launch {
            val outcome = CoreOutcome.action("signOut") { core.signOut() }
            if (outcome is CoreOutcome.Failure) _signOutError.value = outcome.error
        }
    }

    val state: StateFlow<AppState> = combine(core.sessionStates(), startup) { session, boot ->
        when (session) {
            is SessionState.SignedIn -> AppState.SignedIn(session.account)
            SessionState.SignedOut -> AppState.SignedOut
            SessionState.Unknown -> when (boot) {
                is StartupState.Failed -> AppState.StartupFailed(boot.error)
                StartupState.Starting, StartupState.Ready -> AppState.Loading
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, AppState.Loading)
}
