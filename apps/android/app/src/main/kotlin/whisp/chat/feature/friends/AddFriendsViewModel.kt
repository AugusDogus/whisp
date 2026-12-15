package whisp.chat.feature.friends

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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import whisp.chat.core.FriendRequest
import whisp.chat.core.Relationship
import whisp.chat.core.UserSearchResult
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.data.UiError
import whisp.chat.data.friendRequestSnapshots

sealed interface UserSearch {
    data object Idle : UserSearch

    data class Searching(val query: String) : UserSearch

    data class Results(val query: String, val users: List<UserSearchResult>) : UserSearch

    /** The query is your own @username (search never returns you). */
    data class Yourself(val query: String) : UserSearch

    data class Failed(val query: String, val error: UiError) : UserSearch
}

data class AddFriendsUiState(
    val query: String = "",
    val search: UserSearch = UserSearch.Idle,
    val requests: List<FriendRequest> = emptyList(),
    /** Requests and users with an action in flight; their buttons are disabled. */
    val busyIds: Set<String> = emptySet(),
    /** Pull to refresh is reloading the requests. */
    val refreshing: Boolean = false,
)

sealed interface AddFriendsMessage {
    data class RequestSent(val name: String) : AddFriendsMessage

    data class Accepted(val name: String) : AddFriendsMessage

    data class Failed(val error: UiError) : AddFriendsMessage
}

/**
 * Mirrors Expo `add-friends-panel.tsx`: exact-username search, send, accept, decline.
 * [ownUsername] answers a search for yourself; [linkedUsername] (a friend link) is
 * searched for at once.
 */
class AddFriendsViewModel(
    private val core: WhispCoreInterface,
    private val ownUsername: String? = null,
    linkedUsername: String? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(AddFriendsUiState())
    val state: StateFlow<AddFriendsUiState> = _state.asStateFlow()

    private val _messages = Channel<AddFriendsMessage>(Channel.BUFFERED)
    val messages: Flow<AddFriendsMessage> = _messages.receiveAsFlow()

    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            core.friendRequestSnapshots().collect { requests -> _state.update { it.copy(requests = requests) } }
        }
        viewModelScope.launch {
            // Loads and publishes; the listener above picks it up.
            CoreOutcome.of("friendRequests") { core.friendRequests() }
        }
        linkedUsername?.let(::searchNow)
    }

    /** Pull to refresh: reloads friend requests (the listener publishes them). */
    fun refresh() {
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            val outcome = CoreOutcome.of("friendRequests") { core.friendRequests() }
            _state.update { it.copy(refreshing = false) }
            if (outcome is CoreOutcome.Failure) _messages.send(AddFriendsMessage.Failed(outcome.error))
        }
    }

    /** Searches [SEARCH_DELAY_MS] after typing stops. Usernames are 1 to 64 characters. */
    fun setQuery(query: String) = updateQuery(query, SEARCH_DELAY_MS)

    /** A scanned or opened friend link: fills the field and searches without the typing pause. */
    fun searchNow(username: String) = updateQuery(username, 0L)

    private fun updateQuery(query: String, pause: Long) {
        _state.update { it.copy(query = query) }
        searchJob?.cancel()
        val needle = query.trim()
        if (needle.isEmpty() || needle.length > MAX_QUERY) {
            _state.update { it.copy(search = UserSearch.Idle) }
            return
        }
        searchJob = viewModelScope.launch {
            delay(pause)
            search(needle)
        }
    }

    fun retrySearch() {
        val failed = _state.value.search as? UserSearch.Failed ?: return
        searchJob?.cancel()
        searchJob = viewModelScope.launch { search(failed.query) }
    }

    private suspend fun search(needle: String) {
        if (ownUsername != null && needle.removePrefix("@").trim().equals(ownUsername, ignoreCase = true)) {
            _state.update { it.copy(search = UserSearch.Yourself(needle)) }
            return
        }
        _state.update { it.copy(search = UserSearch.Searching(needle)) }
        val search = when (val outcome = CoreOutcome.action("searchUsers") { core.searchUsers(needle) }) {
            is CoreOutcome.Success -> UserSearch.Results(needle, outcome.value)
            is CoreOutcome.Failure -> UserSearch.Failed(needle, outcome.error)
        }
        _state.update { it.copy(search = search) }
    }

    fun sendRequest(user: UserSearchResult) = busy(user.id) {
        when (val outcome = CoreOutcome.action("sendFriendRequest") { core.sendFriendRequest(user.id) }) {
            is CoreOutcome.Success -> {
                markRelationship(user.id, Relationship.REQUEST_PENDING)
                _messages.send(AddFriendsMessage.RequestSent(user.name))
            }
            is CoreOutcome.Failure -> _messages.send(AddFriendsMessage.Failed(outcome.error))
        }
    }

    fun accept(request: FriendRequest) = busy(request.requestId) {
        when (val outcome = CoreOutcome.action("acceptFriendRequest") { core.acceptFriendRequest(request.requestId) }) {
            is CoreOutcome.Success -> {
                markRelationship(request.fromUserId, Relationship.FRIEND)
                _messages.send(AddFriendsMessage.Accepted(request.fromName))
                // The new friend's row comes with the next friends list.
                CoreOutcome.of("friends") { core.friends() }
            }
            is CoreOutcome.Failure -> _messages.send(AddFriendsMessage.Failed(outcome.error))
        }
    }

    fun decline(request: FriendRequest) = busy(request.requestId) {
        val outcome = CoreOutcome.action("declineFriendRequest") { core.declineFriendRequest(request.requestId) }
        // NotFound: it was no longer pending; the core already dropped it.
        if (outcome is CoreOutcome.Failure && outcome.error != UiError.Gone) {
            _messages.send(AddFriendsMessage.Failed(outcome.error))
        }
    }

    private fun markRelationship(userId: String, relationship: Relationship) = _state.update { state ->
        val search = state.search as? UserSearch.Results ?: return@update state
        state.copy(
            search = search.copy(
                users = search.users.map { if (it.id == userId) it.copy(relationship = relationship) else it },
            ),
        )
    }

    private fun busy(id: String, block: suspend () -> Unit) {
        if (id in _state.value.busyIds) return
        _state.update { it.copy(busyIds = it.busyIds + id) }
        viewModelScope.launch {
            try {
                block()
            } finally {
                _state.update { it.copy(busyIds = it.busyIds - id) }
            }
        }
    }

    private companion object {
        const val SEARCH_DELAY_MS = 350L
        const val MAX_QUERY = 64
    }
}
