package whisp.chat.ui.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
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

class RootViewModel(core: WhispCoreInterface, startup: StateFlow<StartupState>) : ViewModel() {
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
