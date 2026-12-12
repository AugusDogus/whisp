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
import whisp.chat.core.MediaKind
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

    /**
     * Decrypted, but the photo could not be decoded or the video could not be played.
     * Never shown, so it stays unread; Try again opens it afresh.
     */
    data class Unreadable(val kind: MediaKind, val position: ViewerPosition) : ViewerUiState

    /** Released: the plaintext is gone and the viewer must not show it again. */
    data object Closed : ViewerUiState
}

/**
 * One-time viewing of a queue of whisps (one sender's unread whisps, oldest first):
 * open (decrypt to a private temp file), acknowledge only after the whisp is
 * actually on screen, and release (delete plaintext) when moving on, closing, the
 * app stopping, or this view model being cleared, whichever comes first.
 *
 * Once a whisp is on screen and acknowledged, the next is decrypted ahead
 * ([upNext]), so a tap shows it at once while the old one burns (spec 0.2: the
 * burn overlaps the next decrypt, never delays it). Opening ahead waits for that
 * acknowledgement so the core never runs the two at once, acknowledges nothing
 * itself, and its plaintext is released with everything else when the viewer closes.
 */
class ViewerViewModel(
    private val core: WhispCoreInterface,
    private val deliveryIds: List<String>,
    /** Acknowledge and release must finish even after this view model is cleared. */
    private val applicationScope: CoroutineScope,
) : ViewModel() {
    private val _state = MutableStateFlow<ViewerUiState>(ViewerUiState.Opening(ViewerPosition(0, deliveryIds.size)))
    val state: StateFlow<ViewerUiState> = _state.asStateFlow()

    private val _upNext = MutableStateFlow<OpenedWhisp?>(null)

    /** The next whisp, already decrypted while the current one shows; null until it is. */
    val upNext: StateFlow<OpenedWhisp?> = _upNext.asStateFlow()

    private var index = 0

    /** Opens that finished for a queue position that was not on screen yet. */
    private val ahead = mutableMapOf<Int, CoreOutcome<OpenedWhisp>>()
    private val opening = mutableSetOf<Int>()
    private val drawn = mutableSetOf<String>()
    private val acknowledged = mutableSetOf<String>()
    private val released = mutableSetOf<String>()

    init {
        if (deliveryIds.isEmpty()) _state.value = ViewerUiState.Closed else open()
    }

    fun retry() {
        when (_state.value) {
            is ViewerUiState.Failed -> open()
            is ViewerUiState.Unreadable -> reopen(deliveryIds[index])
            else -> Unit
        }
    }

    /**
     * Call when [deliveryId]'s media turned out unreadable (a photo that will not decode,
     * a video that will not play) before it was drawn: it was never seen, so it stays
     * unread and is offered again.
     */
    fun onUnreadable(deliveryId: String) {
        val showing = _state.value as? ViewerUiState.Showing ?: return
        if (showing.whisp.deliveryId != deliveryId || deliveryId in drawn) return
        _state.value = ViewerUiState.Unreadable(showing.whisp.mediaKind, showing.position)
        openAhead()
    }

    /** Deletes [id]'s unreadable plaintext, then opens it again from the server. */
    private fun reopen(id: String) {
        _state.value = ViewerUiState.Opening(position())
        applicationScope.launch {
            try {
                core.releaseWhisp(id)
            } catch (e: CoreException) {
                Log.w(TAG, "releaseWhisp failed for delivery $id: ${e.message}")
                Observability.record(e, "release whisp")
            }
            withContext(Dispatchers.Main) {
                if (_state.value is ViewerUiState.Opening && deliveryIds.getOrNull(index) == id) load(index)
            }
        }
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
        // A failure opening ahead may have passed (a busy server): open it again now.
        val ready = ahead.remove(index) as? CoreOutcome.Success
        if (ready != null) {
            showConfirmed(ready.value)
        } else {
            open()
            _upNext.value = null
        }
    }

    /**
     * Shows [whisp], opened ahead, only once the server confirms it is still unviewed:
     * another of the account's devices may have viewed it since. Unconfirmed, the core
     * deleted it, so a retry opens it again.
     */
    private fun showConfirmed(whisp: OpenedWhisp) {
        val at = index
        val id = whisp.deliveryId
        applicationScope.launch {
            val outcome = try {
                core.confirmUnviewed(id)
                CoreOutcome.Success(whisp)
            } catch (e: CoreException) {
                Observability.record(e, "confirm whisp unviewed")
                CoreOutcome.Failure(UiError.from(e))
            }
            withContext(Dispatchers.Main) {
                if (_state.value == ViewerUiState.Closed || at != index || id in released) {
                    if (outcome is CoreOutcome.Success) releaseNow(id)
                    return@withContext
                }
                show(outcome)
                // Only once the tapped whisp is on screen: the screen drops photos neither shown nor next.
                _upNext.value = null
            }
        }
    }

    /** Close the viewer: deletes the current plaintext, and any opened ahead. Idempotent. */
    fun close() {
        if (_state.value == ViewerUiState.Closed) return
        _state.value = ViewerUiState.Closed
        finish(deliveryIds[index])
        releaseAhead()
    }

    override fun onCleared() {
        if (deliveryIds.isNotEmpty()) {
            finish(deliveryIds[index])
            releaseAhead()
        }
    }

    /** Whatever was opened (or is opening) past the current whisp, released unseen. */
    private fun releaseAhead() {
        _upNext.value = null
        for (i in index + 1 until deliveryIds.size) {
            if (i in opening || i in ahead) release(deliveryIds[i])
        }
        ahead.clear()
    }

    private fun position() = ViewerPosition(index, deliveryIds.size)

    private fun open() {
        _state.value = ViewerUiState.Opening(position())
        load(index)
    }

    /**
     * Shows [outcome] for the current position. A failure starts opening the next one
     * right away; a whisp opens the next once it has been acknowledged ([acknowledge]).
     */
    private fun show(outcome: CoreOutcome<OpenedWhisp>) {
        val position = position()
        _state.value = when (outcome) {
            is CoreOutcome.Success -> ViewerUiState.Showing(outcome.value, position)
            is CoreOutcome.Failure -> ViewerUiState.Failed(outcome.error, position)
        }
        if (outcome is CoreOutcome.Failure) openAhead()
    }

    /** Starts decrypting the whisp after the current one, unless there is none or the viewer closed. */
    private fun openAhead() {
        if (_state.value != ViewerUiState.Closed && index + 1 < deliveryIds.size) load(index + 1)
    }

    /** Decrypts the whisp at queue position [at], for now or ahead of time. */
    private fun load(at: Int) {
        if (!opening.add(at)) return
        val id = deliveryIds[at]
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
                opening.remove(at)
                if (_state.value == ViewerUiState.Closed || id in released) {
                    // Closed, skipped or cleared while decrypting: an earlier release may
                    // have run before the plaintext existed, so release again (idempotent).
                    if (outcome is CoreOutcome.Success) releaseNow(id)
                    return@withContext
                }
                when {
                    at == index -> show(outcome)
                    at > index -> {
                        ahead[at] = outcome
                        if (at == index + 1) _upNext.value = (outcome as? CoreOutcome.Success)?.value
                    }
                }
            }
        }
    }

    /**
     * Leaving [id]: it counts as viewed once drawn, even if the fade-in was cut short.
     * Acknowledge and release run concurrently: the core takes them in either order,
     * so the plaintext is deleted without waiting for the server.
     */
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
                // Only the server's confirmation is missing: the core recorded the
                // view first, never opens this whisp again, and retries the receipt
                // on every inbox refresh. Logged for diagnosis.
                Log.w(TAG, "acknowledgeViewed failed for delivery $id: ${e.message}")
                Observability.record(e, "acknowledge whisp")
            }
            // Still on screen: now open the next one ahead of its tap.
            withContext(Dispatchers.Main) { if (deliveryIds.getOrNull(index) == id) openAhead() }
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
