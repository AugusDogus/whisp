package whisp.chat.feature.viewer

import whisp.chat.observability.Observability
import android.util.Log
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import whisp.chat.core.CoreException
import whisp.chat.core.OpenedWhisp
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.data.UiError

/** Which whisp of the queue is on screen (for the story-style progress segments). */
data class ViewerPosition(val index: Int, val count: Int) {
    val isLast: Boolean get() = index == count - 1
}

sealed interface ViewerUiState {
    data class Opening(val position: ViewerPosition) : ViewerUiState

    data class Showing(val whisp: OpenedWhisp, val position: ViewerPosition) : ViewerUiState

    data class Failed(val error: UiError, val position: ViewerPosition) : ViewerUiState

    /** Released: the plaintext is gone and the viewer must not show it again. */
    data object Closed : ViewerUiState
}

/**
 * One-time viewing of a queue of whisps (one sender's unread whisps, oldest first):
 * open (decrypt to a private temp file), acknowledge only after the whisp is
 * actually on screen, and release (delete plaintext) when moving on, closing, the
 * app stopping, or this view model being cleared, whichever comes first.
 */
class ViewerViewModel(
    private val core: WhispCoreInterface,
    private val deliveryIds: List<String>,
    /** Acknowledge and release must finish even after this view model is cleared. */
    private val applicationScope: CoroutineScope,
) : ViewModel() {
    private val _state = MutableStateFlow<ViewerUiState>(ViewerUiState.Opening(ViewerPosition(0, deliveryIds.size)))
    val state: StateFlow<ViewerUiState> = _state.asStateFlow()

    private var index = 0
    private val drawn = mutableSetOf<String>()
    private val acknowledged = mutableSetOf<String>()
    private val released = mutableSetOf<String>()

    init {
        if (deliveryIds.isEmpty()) _state.value = ViewerUiState.Closed else open()
    }

    fun retry() {
        if (_state.value is ViewerUiState.Failed) open()
    }

    /** Call when [deliveryId]'s media first rendered on screen, even partly faded in. */
    fun onDrawn(deliveryId: String) {
        drawn += deliveryId
    }

    /**
     * Call once [deliveryId] has fully appeared. Acknowledges it only if it is still
     * the whisp on screen: a late callback from outgoing content must not retire
     * whichever whisp replaced it.
     */
    fun onDisplayed(deliveryId: String) {
        val showing = _state.value as? ViewerUiState.Showing ?: return
        if (showing.whisp.deliveryId == deliveryId) acknowledge(deliveryId)
    }

    /** Tap: release the current whisp and show the next, or close after the last. */
    fun next() {
        if (_state.value == ViewerUiState.Closed) return
        finish(deliveryIds[index])
        if (index + 1 >= deliveryIds.size) {
            _state.value = ViewerUiState.Closed
            return
        }
        index += 1
        open()
    }

    /** Close the viewer: deletes the current plaintext. Idempotent. */
    fun close() {
        if (_state.value == ViewerUiState.Closed) return
        _state.value = ViewerUiState.Closed
        finish(deliveryIds[index])
    }

    override fun onCleared() {
        if (deliveryIds.isNotEmpty()) finish(deliveryIds[index])
    }

    private fun position() = ViewerPosition(index, deliveryIds.size)

    private fun open() {
        val id = deliveryIds[index]
        val position = position()
        _state.value = ViewerUiState.Opening(position)
        // Not viewModelScope: cancelling the call does not stop the core's blocking
        // decrypt, which would then leave plaintext on disk that nobody releases.
        applicationScope.launch {
            val outcome = try {
                CoreOutcome.Success(core.openWhisp(id))
            } catch (e: CoreException) {
                // The viewer shows plain wording; the kind and operation go to crash reporting.
                Observability.record(e, "open whisp")
                CoreOutcome.Failure(UiError.from(e))
            }
            withContext(Dispatchers.Main) {
                if (_state.value == ViewerUiState.Closed || id in released) {
                    // Closed, skipped or cleared while decrypting: an earlier release may
                    // have run before the plaintext existed, so release again (idempotent).
                    if (outcome is CoreOutcome.Success) releaseNow(id)
                    return@withContext
                }
                _state.value = when (outcome) {
                    is CoreOutcome.Success -> ViewerUiState.Showing(outcome.value, position)
                    is CoreOutcome.Failure -> ViewerUiState.Failed(outcome.error, position)
                }
            }
        }
    }

    /** Leaving [id]: it counts as viewed once drawn, even if the fade-in was cut short. */
    private fun finish(id: String) {
        if (id in drawn) acknowledge(id)
        release(id)
    }

    private fun acknowledge(id: String) {
        if (!acknowledged.add(id)) return
        applicationScope.launch {
            try {
                core.acknowledgeViewed(id)
            } catch (e: CoreException) {
                // The whisp was seen; the server just doesn't know yet. It stays
                // unread there and is retried on the next open. Logged for diagnosis.
                Log.w(TAG, "acknowledgeViewed failed for delivery $id: ${e.message}")
                Observability.record(e, "acknowledge whisp")
            }
        }
    }

    private fun release(id: String) {
        if (released.add(id)) releaseNow(id)
    }

    private fun releaseNow(id: String) {
        applicationScope.launch {
            try {
                core.releaseWhisp(id)
            } catch (e: CoreException) {
                // purgePlaintext at the next launch removes anything left behind.
                Log.w(TAG, "releaseWhisp failed for delivery $id: ${e.message}")
                Observability.record(e, "release whisp")
            }
        }
    }

    private companion object {
        const val TAG = "WhispViewer"
    }
}
