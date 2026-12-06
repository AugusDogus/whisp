package whisp.chat.feature.viewer

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import whisp.chat.core.CoreException
import whisp.chat.core.OpenedWhisp
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.data.UiError

sealed interface ViewerUiState {
    data object Opening : ViewerUiState

    data class Showing(val whisp: OpenedWhisp) : ViewerUiState

    data class Failed(val error: UiError) : ViewerUiState

    /** Released: the plaintext is gone and the viewer must not show it again. */
    data object Closed : ViewerUiState
}

/**
 * One-time viewing: open (decrypt to a private temp file), acknowledge only after
 * the image is actually on screen, and release (delete plaintext) when the viewer
 * closes, the app stops, or this view model is cleared, whichever comes first.
 */
class ViewerViewModel(
    private val core: WhispCoreInterface,
    private val deliveryId: String,
    /** Release must finish even after this view model is cleared. */
    private val applicationScope: CoroutineScope,
) : ViewModel() {
    private val _state = MutableStateFlow<ViewerUiState>(ViewerUiState.Opening)
    val state: StateFlow<ViewerUiState> = _state.asStateFlow()

    private var acknowledged = false
    private var released = false

    init {
        open()
    }

    fun retry() {
        if (_state.value is ViewerUiState.Failed) open()
    }

    /** Call once the decoded image has been drawn. Idempotent. */
    fun onDisplayed() {
        if (acknowledged || _state.value !is ViewerUiState.Showing) return
        acknowledged = true
        applicationScope.launch {
            try {
                core.acknowledgeViewed(deliveryId)
            } catch (e: CoreException) {
                // The whisp was seen; the server just doesn't know yet. It stays
                // unread there and is retried on the next open. Log for diagnosis.
                Log.w(TAG, "acknowledgeViewed failed for delivery $deliveryId: ${e.message}")
            }
        }
    }

    /** Close the viewer: deletes the plaintext. Idempotent. */
    fun close() {
        _state.value = ViewerUiState.Closed
        release()
    }

    override fun onCleared() {
        release()
    }

    private fun open() {
        _state.value = ViewerUiState.Opening
        viewModelScope.launch {
            val outcome = CoreOutcome.of { core.openWhisp(deliveryId) }
            if (_state.value == ViewerUiState.Closed) {
                // Closed while decrypting: the earlier release may have run before the
                // plaintext existed, so release again (idempotent) and stay closed.
                if (outcome is CoreOutcome.Success) releaseNow()
                return@launch
            }
            _state.value = when (outcome) {
                is CoreOutcome.Success -> ViewerUiState.Showing(outcome.value)
                is CoreOutcome.Failure -> ViewerUiState.Failed(outcome.error)
            }
        }
    }

    private fun release() {
        if (released) return
        released = true
        releaseNow()
    }

    private fun releaseNow() {
        applicationScope.launch {
            try {
                core.releaseWhisp(deliveryId)
            } catch (e: CoreException) {
                // purgePlaintext at the next launch removes anything left behind.
                Log.w(TAG, "releaseWhisp failed for delivery $deliveryId: ${e.message}")
            }
        }
    }

    private companion object {
        const val TAG = "WhispViewer"
    }
}
