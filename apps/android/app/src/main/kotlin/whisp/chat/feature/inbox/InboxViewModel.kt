package whisp.chat.feature.inbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import whisp.chat.core.Friend
import whisp.chat.core.InboxItem
import whisp.chat.core.OutboxItem
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.data.UiError
import whisp.chat.data.inboxSnapshots
import whisp.chat.data.outboxSnapshots
import whisp.chat.feature.send.SendScheduling
import whisp.chat.feature.send.SendStart

data class InboxUiState(
    val inbox: List<InboxItem> = emptyList(),
    val outbox: List<OutboxItem> = emptyList(),
    val friends: List<Friend> = emptyList(),
    val refreshing: Boolean = true,
    /** Why the last refresh could not load everything; lists keep their last values. */
    val error: UiError? = null,
) {
    val isEmpty: Boolean
        get() = inbox.isEmpty() && outbox.isEmpty() && friends.isEmpty()

    fun friendName(id: String): String? = friends.firstOrNull { it.id == id }?.name
}

class InboxViewModel(
    private val core: WhispCoreInterface,
    private val sends: SendScheduling,
) : ViewModel() {
    private val _state = MutableStateFlow(InboxUiState())
    val state: StateFlow<InboxUiState> = _state.asStateFlow()

    private val _errors = Channel<UiError>(Channel.BUFFERED)

    /** One-shot failures of row actions (retry, dismiss). */
    val actionErrors: Flow<UiError> = _errors.receiveAsFlow()

    init {
        viewModelScope.launch { core.inboxSnapshots().collect { items -> _state.update { it.copy(inbox = items) } } }
        viewModelScope.launch { core.outboxSnapshots().collect { items -> _state.update { it.copy(outbox = items) } } }
        refresh()
    }

    fun refresh() {
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            val inbox = async { CoreOutcome.of { core.refreshInbox() } }
            val outbox = async { CoreOutcome.of { core.outbox() } }
            val friends = async { CoreOutcome.of { core.friends() } }
            val results = listOf(inbox.await(), outbox.await(), friends.await())
            _state.update { current ->
                current.copy(
                    inbox = inbox.await().valueOr(current.inbox),
                    outbox = outbox.await().valueOr(current.outbox),
                    friends = friends.await().valueOr(current.friends),
                    refreshing = false,
                    error = results.filterIsInstance<CoreOutcome.Failure>().firstOrNull()?.error,
                )
            }
        }
    }

    fun retry(jobId: String) = act {
        core.retrySend(jobId)
        sends.enqueue(jobId, SendStart.Retry)
    }

    fun dismiss(jobId: String) = act { core.dismissSend(jobId) }

    private fun act(block: suspend () -> Unit) {
        viewModelScope.launch {
            val outcome = CoreOutcome.of(block)
            if (outcome is CoreOutcome.Failure) _errors.send(outcome.error)
        }
    }

    private fun <T> CoreOutcome<T>.valueOr(fallback: T): T = when (this) {
        is CoreOutcome.Success -> value
        is CoreOutcome.Failure -> fallback
    }
}
