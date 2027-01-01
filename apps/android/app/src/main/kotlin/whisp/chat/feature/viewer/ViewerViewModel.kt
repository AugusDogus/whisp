package whisp.chat.feature.viewer

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import whisp.chat.core.CoreException
import whisp.chat.core.MediaKind
import whisp.chat.core.OpenedWhisp
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.UiError
import whisp.chat.observability.Observability
import whisp.chat.observability.TelemetryRecord
import whisp.chat.observability.TelemetryRecord.ViewerStage

private fun OpenedWhisp.displayStage() = if (mediaKind == MediaKind.PHOTO) ViewerStage.PHOTO else ViewerStage.VIDEO

/** Which whisp of the queue is on screen (for the story-style progress segments). */
data class ViewerPosition(val index: Int, val count: Int) {
    val isLast: Boolean get() = index == count - 1
}

sealed interface ViewerUiState {
    data class Opening(val position: ViewerPosition) : ViewerUiState

    data class Showing(val whisp: OpenedWhisp, val position: ViewerPosition) : ViewerUiState

    // A failed claim may already have reached the server.
    data class Failed(val error: UiError, val position: ViewerPosition, val claimAttempted: Boolean = false) : ViewerUiState {
        val canSkipForNow: Boolean get() = !claimAttempted && error.retryable
    }

    /**
     * Decrypted, but the photo could not be decoded or the video could not be played.
     * Retry only in this viewer using the already claimed private file.
     */
    data class Unreadable(val kind: MediaKind, val position: ViewerPosition) : ViewerUiState

    /** Released: the plaintext is gone and the viewer must not show it again. */
    data object Closed : ViewerUiState
}

/**
 * One-time viewing of a queue of whisps (one sender's unread whisps, oldest first):
 * prepare a private file, claim before showing, acknowledge once the whisp is
 * actually on screen, and release (delete plaintext) when moving on, closing, the
 * app stopping, or this view model being cleared, whichever comes first.
 *
 * Once a whisp is on screen and acknowledged, the next is decrypted ahead
 * ([upNext]), so a tap can claim it while the old one burns. Opening ahead waits for that
 * acknowledgement so the core never runs the two at once, acknowledges nothing
 * itself, and its plaintext is released with everything else when the viewer closes.
 */
class ViewerViewModel(
    private val core: WhispCoreInterface,
    private val deliveryIds: List<String>,
    /** Acknowledge and release must finish even after this view model is cleared. */
    private val applicationScope: CoroutineScope,
    private val replaySenderId: String? = null,
    private val onViewed: (String) -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow<ViewerUiState>(ViewerUiState.Opening(ViewerPosition(0, deliveryIds.size)))
    val state: StateFlow<ViewerUiState> = _state.asStateFlow()

    private val _upNext = MutableStateFlow<OpenedWhisp?>(null)

    /** The next whisp, already decrypted while the current one shows; null until it is. */
    val upNext: StateFlow<OpenedWhisp?> = _upNext.asStateFlow()

    private var index = 0
    private var claiming = false
    // Keep the uncertainty across retries of this delivery.
    private var claimAttempted = false
    private var failedPlayback: ViewerUiState.Showing? = null
    private var recreation: Job? = null
    /** Non-empty once a 2-minute replay batch has been authorized and decrypted. */
    private var replayWhisps: List<OpenedWhisp> = emptyList()

    /** Opens that finished for a queue position that was not on screen yet. */
    private val ahead = mutableMapOf<Int, OpenedWhisp>()
    private val opening = mutableSetOf<Int>()
    private val drawn = mutableSetOf<String>()
    private val acknowledged = mutableSetOf<String>()
    private val released = mutableSetOf<String>()

    init {
        when {
            replaySenderId != null -> openReplay(replaySenderId)
            deliveryIds.isEmpty() -> _state.value = ViewerUiState.Closed
            else -> open()
        }
    }

    fun retry() {
        when (_state.value) {
            is ViewerUiState.Failed -> if (replaySenderId != null) openReplay(replaySenderId) else open()
            is ViewerUiState.Unreadable -> failedPlayback?.let {
                _state.value = it
                failedPlayback = null
            }
            else -> Unit
        }
    }

    /**
     * Call when [deliveryId]'s media turned out unreadable (a photo that will not decode,
     * a video that will not play) before it was drawn. Playback can retry in place.
     */
    fun onUnreadable(deliveryId: String) {
        val showing = _state.value as? ViewerUiState.Showing ?: return
        if (showing.whisp.deliveryId != deliveryId || deliveryId in drawn) return
        Observability.record(TelemetryRecord.viewerMedia(showing.whisp.displayStage()))
        failedPlayback = showing
        _state.value = ViewerUiState.Unreadable(showing.whisp.mediaKind, showing.position)
        openAhead()
    }

    /** Called by the visible route only. Never interrupt a slow transfer or consume a view. */
    internal fun reportSlowViewer() {
        val stage = when (val current = _state.value) {
            is ViewerUiState.Opening -> if (claiming) ViewerStage.CLAIM else ViewerStage.OPEN
            is ViewerUiState.Showing -> {
                if (current.whisp.deliveryId in drawn || current.whisp.deliveryId in acknowledged) return
                current.whisp.displayStage()
            }
            else -> return
        }
        Observability.record(TelemetryRecord.viewerMedia(stage, slow = true))
    }

    /** Call when [deliveryId]'s media first rendered on screen, even partly faded in. */
    fun onDrawn(deliveryId: String) {
        val showing = _state.value as? ViewerUiState.Showing ?: return
        if (showing.whisp.deliveryId == deliveryId) drawn += deliveryId
    }

    /**
     * Call once [deliveryId] has fully appeared. Acknowledges it only if it is still
     * the whisp on screen: a late callback from outgoing content must not retire
     * whichever whisp replaced it.
     */
    fun onDisplayed(deliveryId: String) {
        val showing = _state.value as? ViewerUiState.Showing ?: return
        if (showing.whisp.deliveryId != deliveryId) return
        drawn += deliveryId
        if (replaySenderId == null) acknowledge(deliveryId)
    }

    fun next() {
        val current = _state.value as? ViewerUiState.Showing ?: return
        if (current.whisp.deliveryId in drawn) advance()
    }

    fun skipFailed() {
        when (_state.value) {
            is ViewerUiState.Failed, is ViewerUiState.Unreadable -> advance()
            else -> Unit
        }
    }

    private fun advance() {
        if (replaySenderId != null) {
            val current = replayWhisps.getOrNull(index)
            if (current != null) release(current.deliveryId)
            if (index + 1 >= replayWhisps.size) {
                _state.value = ViewerUiState.Closed
                return
            }
            index += 1
            val nextWhisp = replayWhisps[index]
            _state.value = ViewerUiState.Showing(nextWhisp, ViewerPosition(index, replayWhisps.size))
            _upNext.value = replayWhisps.getOrNull(index + 1)
            return
        }
        finish(deliveryIds[index])
        if (index + 1 >= deliveryIds.size) {
            _state.value = ViewerUiState.Closed
            return
        }
        index += 1
        claimAttempted = false
        // A failure opening ahead may have passed (a busy server): open it again now.
        val ready = ahead.remove(index)
        if (ready != null) {
            showConfirmed(ready)
        } else {
            open()
            _upNext.value = null
        }
    }

    /**
     * Claim every prepared file just before display, including a download that
     * finished after the tap. Losing the claim never publishes Showing.
     */
    private fun showConfirmed(whisp: OpenedWhisp) {
        val at = index
        claimAttempted = true
        claiming = true
        _state.value = ViewerUiState.Opening(position())
        val id = whisp.deliveryId
        applicationScope.launch {
            if (_state.value == ViewerUiState.Closed) return@launch
            val failure = try {
                core.confirmUnviewed(id)
                null
            } catch (e: CoreException) {
                e
            }
            // The claim removes this delivery from the inbox even if the viewer
            // closes before the first frame. Notification work must not delay it.
            if (failure == null) applicationScope.launch { onViewed(id) }
            withContext(Dispatchers.Main) {
                claiming = false
                if (_state.value == ViewerUiState.Closed || at != index || id in released) {
                    if (failure == null) releaseNow(id)
                    return@withContext
                }
                if (failure == null) {
                    _state.value = ViewerUiState.Showing(whisp, position())
                } else {
                    Observability.record(TelemetryRecord.viewerFailure(failure, claiming = true))
                    fail(failure)
                }
                // Only once the tapped whisp is on screen: the screen drops photos neither shown nor next.
                _upNext.value = null
            }
        }
    }

    /** The viewer is on screen, perhaps in a recreated activity. */
    fun onStart() {
        recreation?.cancel()
        recreation = null
    }

    /**
     * The viewer left the screen. While its activity is [recreating] the viewing goes on,
     * unless the new one never shows it (the screen turned off meanwhile).
     */
    fun onStop(recreating: Boolean) {
        if (!recreating) return close()
        recreation?.cancel()
        recreation = viewModelScope.launch {
            delay(RECREATION_MS)
            close()
        }
    }

    /** Close the viewer: deletes the current plaintext, and any opened ahead. Idempotent. */
    fun close() {
        if (_state.value == ViewerUiState.Closed) return
        _state.value = ViewerUiState.Closed
        if (replaySenderId != null) {
            _upNext.value = null
            replayWhisps.forEach { release(it.deliveryId) }
            return
        }
        finish(deliveryIds[index])
        releaseAhead()
    }

    override fun onCleared() {
        close()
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

    private fun openReplay(senderId: String) {
        _state.value = ViewerUiState.Opening(ViewerPosition(0, deliveryIds.size.coerceAtLeast(1)))
        applicationScope.launch {
            val whisps = try {
                core.openReplay(senderId)
            } catch (e: CoreException) {
                withContext(Dispatchers.Main) {
                    if (_state.value != ViewerUiState.Closed) {
                        Observability.record(TelemetryRecord.viewerFailure(e))
                        _state.value = ViewerUiState.Failed(
                            UiError.from(e),
                            ViewerPosition(0, deliveryIds.size.coerceAtLeast(1)),
                            claimAttempted = false,
                        )
                    }
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                if (_state.value == ViewerUiState.Closed) {
                    whisps.forEach { releaseNow(it.deliveryId) }
                    return@withContext
                }
                if (whisps.isEmpty()) {
                    _state.value = ViewerUiState.Closed
                    return@withContext
                }
                replayWhisps = whisps
                index = 0
                _state.value = ViewerUiState.Showing(whisps[0], ViewerPosition(0, whisps.size))
                _upNext.value = whisps.getOrNull(1)
            }
        }
    }

    private fun fail(error: CoreException) {
        _state.value = ViewerUiState.Failed(UiError.from(error), position(), claimAttempted)
        openAhead()
    }

    /** Starts decrypting the whisp after the current one, unless there is none or the viewer closed. */
    private fun openAhead() {
        if (_state.value != ViewerUiState.Closed && index + 1 < deliveryIds.size && index + 1 !in ahead) load(index + 1)
    }

    /** Decrypts the whisp at queue position [at], for now or ahead of time. */
    private fun load(at: Int) {
        if (!opening.add(at)) return
        val id = deliveryIds[at]
        // Not viewModelScope: cancelling the call does not stop the core's blocking
        // decrypt, which would then leave plaintext on disk that nobody releases.
        applicationScope.launch {
            val whisp = try {
                core.openWhisp(id)
            } catch (e: CoreException) {
                withContext(Dispatchers.Main) {
                    opening.remove(at)
                    if (at == index && _state.value != ViewerUiState.Closed && id !in released) {
                        Observability.record(TelemetryRecord.viewerFailure(e))
                        fail(e)
                    }
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                opening.remove(at)
                if (_state.value == ViewerUiState.Closed || id in released) {
                    // Closed, skipped or cleared while decrypting: an earlier release may
                    // have run before the plaintext existed, so release again (idempotent).
                    releaseNow(id)
                    return@withContext
                }
                when {
                    at == index -> showConfirmed(whisp)
                    at > index -> {
                        ahead[at] = whisp
                        if (at == index + 1) _upNext.value = whisp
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
        failedPlayback = null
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
                Log.w(TAG, "acknowledgeViewed failed: ${e.javaClass.simpleName}")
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
                Log.w(TAG, "releaseWhisp failed: ${e.javaClass.simpleName}")
                Observability.record(e, "release whisp")
            }
        }
    }

    private companion object {
        const val TAG = "WhispViewer"

        /** Ample for a new activity to start, short enough that plaintext never lingers. */
        const val RECREATION_MS = 5_000L
    }
}
