package whisp.chat.feature.camera

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import whisp.chat.core.MediaKind
import whisp.chat.core.SendRequest
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.data.UiError
import whisp.chat.data.inboxSnapshots
import whisp.chat.feature.send.FriendsState
import whisp.chat.feature.send.RecipientPicker
import whisp.chat.feature.send.SendScheduling
import whisp.chat.feature.send.SendStart
import whisp.chat.feature.send.SendStatus
import java.io.File

sealed interface CaptureStage {
    data object Viewfinder : CaptureStage

    data class Review(val photo: File, val picker: RecipientPicker = RecipientPicker()) : CaptureStage
}

sealed interface CameraMessage {
    data class Queued(val recipients: Int) : CameraMessage

    data object CaptureFailed : CameraMessage

    data class SignOutFailed(val error: UiError) : CameraMessage
}

class CameraViewModel(
    private val core: WhispCoreInterface,
    private val captures: CaptureStore,
    private val sends: SendScheduling,
) : ViewModel() {
    private val _stage = MutableStateFlow<CaptureStage>(CaptureStage.Viewfinder)
    val stage: StateFlow<CaptureStage> = _stage.asStateFlow()

    val unreadCount: StateFlow<Int> = core.inboxSnapshots()
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private val _messages = Channel<CameraMessage>(Channel.BUFFERED)
    val messages: Flow<CameraMessage> = _messages.receiveAsFlow()

    init {
        captures.clear()
    }

    fun newCaptureFile(): File = captures.newFile()

    fun onCaptured(photo: File) {
        _stage.value = CaptureStage.Review(photo)
        loadFriends()
    }

    fun onCaptureFailed(photo: File) {
        captures.delete(photo)
        _messages.trySend(CameraMessage.CaptureFailed)
    }

    fun discard() {
        val review = _stage.value as? CaptureStage.Review ?: return
        if (review.picker.send == SendStatus.Enqueueing) return
        captures.delete(review.photo)
        _stage.value = CaptureStage.Viewfinder
    }

    fun loadFriends() {
        updatePicker { it.copy(friends = FriendsState.Loading) }
        viewModelScope.launch {
            val friends = when (val outcome = CoreOutcome.of { core.friends() }) {
                is CoreOutcome.Success -> FriendsState.Loaded(outcome.value.sortedByDescending { it.streak })
                is CoreOutcome.Failure -> FriendsState.Failed(outcome.error)
            }
            updatePicker { picker ->
                val known = (friends as? FriendsState.Loaded)?.friends?.map { it.id }?.toSet()
                picker.copy(
                    friends = friends,
                    selectedIds = if (known == null) picker.selectedIds else picker.selectedIds.filter(known::contains),
                )
            }
        }
    }

    fun setQuery(query: String) = updatePicker { it.copy(query = query) }

    fun toggle(friendId: String) = updatePicker { picker ->
        val ids = picker.selectedIds
        picker.copy(
            selectedIds = if (friendId in ids) ids - friendId else ids + friendId,
            send = if (picker.send is SendStatus.Failed) SendStatus.Idle else picker.send,
        )
    }

    fun send() {
        val review = _stage.value as? CaptureStage.Review ?: return
        val recipients = review.picker.selectedIds
        if (recipients.isEmpty() || review.picker.send == SendStatus.Enqueueing) return
        updatePicker { it.copy(send = SendStatus.Enqueueing) }
        viewModelScope.launch {
            val request = SendRequest(review.photo.absolutePath, MediaKind.PHOTO, recipients)
            when (val outcome = CoreOutcome.of { core.enqueueSend(request) }) {
                is CoreOutcome.Success -> {
                    // The job is durable in Rust's journal; the capture is no longer needed.
                    sends.enqueue(outcome.value, SendStart.New)
                    captures.delete(review.photo)
                    _stage.value = CaptureStage.Viewfinder
                    _messages.trySend(CameraMessage.Queued(recipients.size))
                }
                is CoreOutcome.Failure -> updatePicker { it.copy(send = SendStatus.Failed(outcome.error)) }
            }
        }
    }

    fun signOut() {
        // On success the session listener swaps the whole graph and clears this screen.
        viewModelScope.launch {
            val outcome = CoreOutcome.of { core.signOut() }
            if (outcome is CoreOutcome.Failure) _messages.trySend(CameraMessage.SignOutFailed(outcome.error))
        }
    }

    override fun onCleared() {
        (_stage.value as? CaptureStage.Review)?.let { captures.delete(it.photo) }
    }

    private fun updatePicker(transform: (RecipientPicker) -> RecipientPicker) {
        _stage.update { stage ->
            if (stage is CaptureStage.Review) stage.copy(picker = transform(stage.picker)) else stage
        }
    }
}
