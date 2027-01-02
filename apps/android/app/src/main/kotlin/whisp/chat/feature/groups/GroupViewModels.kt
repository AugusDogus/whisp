package whisp.chat.feature.groups

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import whisp.chat.core.ConversationEncryption
import whisp.chat.core.CoreException
import whisp.chat.core.ConversationTarget
import whisp.chat.core.Friend
import whisp.chat.core.GroupDetails
import whisp.chat.core.GroupHistoryEntry
import whisp.chat.core.GroupMember
import whisp.chat.core.InboxItem
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.data.UiError
import whisp.chat.data.groupInboxSnapshots
import whisp.chat.observability.Observability

/** A loading value as a closed set of states. */
sealed interface Load<out T> {
    data object Loading : Load<Nothing>

    data class Loaded<T>(val value: T) : Load<T>

    data class Failed(val error: UiError) : Load<Nothing>
}

/** Group names: trimmed, 1 to 64 characters (whisp-core rejects anything else). */
object GroupName {
    const val MAX = 64

    fun isValid(name: String): Boolean = name.trim().length in 1..MAX
}

/** The hero's member strip: you, then everyone by name (content contract 12). */
fun memberStrip(members: List<GroupMember>, myId: String): List<GroupMember> =
    members.sortedWith(compareBy<GroupMember>({ it.id != myId }, { it.name.lowercase() }))

/** One member's unread whisps in a group, oldest first. */
data class SenderWhisps(val senderId: String, val name: String, val imageUrl: String?, val items: List<InboxItem>)

data class GroupUiState(
    val details: Load<GroupDetails> = Load.Loading,
    val unread: List<InboxItem> = emptyList(),
    val history: List<GroupHistoryEntry> = emptyList(),
    val refreshing: Boolean = false,
) {
    /** Unread whisps grouped by sender, the sender with the newest unread first. */
    val bySender: List<SenderWhisps>
        get() {
            val members = (details as? Load.Loaded)?.value?.members.orEmpty().associateBy { it.id }
            return unread.groupBy { it.senderId }
                .map { (sender, items) ->
                    val member = members[sender]
                    SenderWhisps(
                        senderId = sender,
                        name = member?.name ?: items.firstNotNullOfOrNull { it.senderName } ?: "",
                        imageUrl = member?.imageUrl,
                        items = items.sortedBy { it.receivedAt },
                    )
                }
                .sortedByDescending { it.items.last().receivedAt }
        }

    /** Recent sent and already-opened group whisps (unread items appear above in [bySender]). */
    val recentHistory: List<GroupHistoryEntry>
        get() {
            val unreadMessageIds = unread.mapTo(HashSet()) { it.messageId }
            return history.filter { entry ->
                entry.sentByMe || (entry.openedByMeAt != null && entry.messageId !in unreadMessageIds)
            }
        }
}

/**
 * Mirrors Expo `group.tsx`: the group's members and unread whisps. The unread list
 * follows `subscribeGroupInbox` (acknowledgments, pushes, foreground refreshes,
 * blocks, leaving), so returning from the viewer needs no reload.
 */
class GroupViewModel(private val core: WhispCoreInterface, private val groupId: String) : ViewModel() {
    private val _state = MutableStateFlow(GroupUiState())
    val state: StateFlow<GroupUiState> = _state.asStateFlow()

    init {
        // Closed with viewModelScope when the screen leaves the back stack.
        viewModelScope.launch {
            core.groupInboxSnapshots(groupId)
                .catch { error ->
                    // Only InvalidInput (an empty id) is documented, and groupInbox rejects that too.
                    if (error !is CoreException) throw error
                    Observability.record(error, "group inbox subscribe")
                }
                .collect { items -> _state.update { it.copy(unread = items) } }
        }
        refresh()
    }

    /**
     * Opening and pull to refresh: details and the group inbox (which also names senders).
     * The core publishes the loaded inbox to the subscription, the only writer of `unread`:
     * the result returned here can be older than a whisp viewed or received meanwhile.
     */
    fun refresh() {
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            val details = async { CoreOutcome.of("group") { core.group(groupId) } }
            val inbox = async { CoreOutcome.of("groupInbox") { core.groupInbox(groupId) } }
            val history = async { CoreOutcome.of("groupHistory") { core.groupHistory(groupId) } }
            val loaded = details.await()
            inbox.await()
            val loadedHistory = history.await()
            _state.update { current ->
                current.copy(
                    details = merge(current.details, loaded),
                    history = (loadedHistory as? CoreOutcome.Success)?.value ?: current.history,
                    refreshing = false,
                )
            }
        }
    }

    /** Back from settings, camera, or viewer: reload members and recent activity. */
    fun reloadDetails() {
        // The first resume comes while the opening refresh is still loading them.
        if (_state.value.refreshing) return
        viewModelScope.launch {
            val details = async { CoreOutcome.of("group") { core.group(groupId) } }
            val history = async { CoreOutcome.of("groupHistory") { core.groupHistory(groupId) } }
            val loaded = details.await()
            val loadedHistory = history.await()
            _state.update { current ->
                current.copy(
                    details = merge(current.details, loaded),
                    history = (loadedHistory as? CoreOutcome.Success)?.value ?: current.history,
                )
            }
        }
    }

    /** Keeps what is on screen when a reload fails. */
    private fun merge(current: Load<GroupDetails>, loaded: CoreOutcome<GroupDetails>): Load<GroupDetails> = when (loaded) {
        is CoreOutcome.Success -> Load.Loaded(loaded.value)
        is CoreOutcome.Failure -> if (current is Load.Loaded) current else Load.Failed(loaded.error)
    }
}

sealed interface GroupSettingsMessage {
    data object Renamed : GroupSettingsMessage

    data object Left : GroupSettingsMessage

    data class Failed(val error: UiError) : GroupSettingsMessage
}

data class GroupSettingsUiState(
    val details: Load<GroupDetails> = Load.Loading,
    val name: String = "",
    val saving: Boolean = false,
    val leaving: Boolean = false,
    /** The group conversation's protection; null until known (or on servers without it). */
    val encryption: ConversationEncryption? = null,
) {
    val canRename: Boolean
        get() {
            val current = (details as? Load.Loaded)?.value?.name ?: return false
            return !saving && GroupName.isValid(name) && name.trim() != current
        }
}

/** Mirrors Expo `group-settings.tsx`: rename, members, add members, leave. */
class GroupSettingsViewModel(private val core: WhispCoreInterface, private val groupId: String) : ViewModel() {
    private val _state = MutableStateFlow(GroupSettingsUiState())
    val state: StateFlow<GroupSettingsUiState> = _state.asStateFlow()

    private val _messages = Channel<GroupSettingsMessage>(Channel.BUFFERED)
    val messages: Flow<GroupSettingsMessage> = _messages.receiveAsFlow()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            val encryption = CoreOutcome.of("conversationEncryption") { core.conversationEncryption(ConversationTarget.Group(groupId)) }
            if (encryption is CoreOutcome.Success) _state.update { it.copy(encryption = encryption.value) }
        }
        viewModelScope.launch {
            when (val outcome = CoreOutcome.of("group") { core.group(groupId) }) {
                is CoreOutcome.Success -> _state.update { current ->
                    val untouched = current.name.isEmpty() || current.name == (current.details as? Load.Loaded)?.value?.name
                    current.copy(
                        details = Load.Loaded(outcome.value),
                        name = if (untouched) outcome.value.name else current.name,
                    )
                }
                is CoreOutcome.Failure -> _state.update {
                    if (it.details is Load.Loaded) it else it.copy(details = Load.Failed(outcome.error))
                }
            }
        }
    }

    fun setName(name: String) = _state.update { it.copy(name = name.take(GroupName.MAX)) }

    fun rename() {
        val state = _state.value
        if (!state.canRename) return
        val name = state.name.trim()
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            when (val outcome = CoreOutcome.action("renameGroup") { core.renameGroup(groupId, name) }) {
                is CoreOutcome.Success -> {
                    _state.update { current ->
                        val details = (current.details as? Load.Loaded)?.value?.copy(name = name)
                        current.copy(saving = false, name = name, details = details?.let { Load.Loaded(it) } ?: current.details)
                    }
                    _messages.send(GroupSettingsMessage.Renamed)
                }
                is CoreOutcome.Failure -> {
                    _state.update { it.copy(saving = false) }
                    _messages.send(GroupSettingsMessage.Failed(outcome.error))
                }
            }
        }
    }

    fun leave() {
        if (_state.value.details !is Load.Loaded) return
        if (_state.value.leaving) return
        _state.update { it.copy(leaving = true) }
        viewModelScope.launch {
            when (val outcome = CoreOutcome.action("leaveGroup") { core.leaveGroup(groupId) }) {
                is CoreOutcome.Success -> _messages.send(GroupSettingsMessage.Left)
                is CoreOutcome.Failure -> {
                    _state.update { it.copy(leaving = false) }
                    _messages.send(GroupSettingsMessage.Failed(outcome.error))
                }
            }
        }
    }
}

/** Creating a group or adding members to one: both pick friends. */
sealed interface MemberPickerMode {
    data object Create : MemberPickerMode

    data class AddTo(val groupId: String) : MemberPickerMode
}

/** Creating a group takes two steps: pick friends, then name the group. */
enum class PickerStep { Pick, Name }

data class MemberPickerUiState(
    val friends: Load<List<Friend>> = Load.Loading,
    val step: PickerStep = PickerStep.Pick,
    /** The group members are added to (add mode), for "All your friends are in <group>". */
    val groupName: String? = null,
    /** Members already in the group (add mode); not offered again. */
    val existing: Set<String> = emptySet(),
    val selected: List<String> = emptyList(),
    val name: String = "",
    val query: String = "",
    val submitting: Boolean = false,
    val error: UiError? = null,
) {
    val candidates: List<Friend>
        get() {
            val all = (friends as? Load.Loaded)?.value.orEmpty().filter { it.id !in existing }
            val needle = query.trim()
            return if (needle.isEmpty()) all else all.filter { it.name.contains(needle, ignoreCase = true) }
        }
}

sealed interface MemberPickerResult {
    data class Created(val groupId: String, val name: String) : MemberPickerResult

    data object Added : MemberPickerResult
}

class MemberPickerViewModel(
    private val core: WhispCoreInterface,
    val mode: MemberPickerMode,
) : ViewModel() {
    private val _state = MutableStateFlow(MemberPickerUiState())
    val state: StateFlow<MemberPickerUiState> = _state.asStateFlow()

    private val _results = Channel<MemberPickerResult>(Channel.BUFFERED)
    val results: Flow<MemberPickerResult> = _results.receiveAsFlow()

    init {
        load()
    }

    fun load() {
        _state.update { it.copy(friends = Load.Loading) }
        viewModelScope.launch {
            val friends = async { CoreOutcome.of("friends") { core.friends() } }
            val existing = (mode as? MemberPickerMode.AddTo)?.let { add -> async { CoreOutcome.of("group") { core.group(add.groupId) } } }
            val members: Set<String> = when (val group = existing?.await()) {
                null -> emptySet()
                is CoreOutcome.Success -> {
                    _state.update { it.copy(groupName = group.value.name) }
                    group.value.members.map(GroupMember::id).toSet()
                }
                is CoreOutcome.Failure -> {
                    _state.update { it.copy(friends = Load.Failed(group.error)) }
                    return@launch
                }
            }
            _state.update {
                it.copy(
                    existing = members,
                    friends = when (val loaded = friends.await()) {
                        is CoreOutcome.Success -> Load.Loaded(loaded.value.sortedBy { friend -> friend.name.lowercase() })
                        is CoreOutcome.Failure -> Load.Failed(loaded.error)
                    },
                )
            }
        }
    }

    fun toggle(friendId: String) = _state.update {
        it.copy(selected = if (friendId in it.selected) it.selected - friendId else it.selected + friendId, error = null)
    }

    fun setName(name: String) = _state.update { it.copy(name = name.take(GroupName.MAX), error = null) }

    fun setQuery(query: String) = _state.update { it.copy(query = query) }

    /** Picking is done: on to naming (creating only, with someone picked). */
    fun next() = _state.update {
        if (mode == MemberPickerMode.Create && it.selected.isNotEmpty()) it.copy(step = PickerStep.Name, error = null) else it
    }

    /** Back from naming to picking; false when there is no earlier step (leave the screen). */
    fun back(): Boolean {
        if (_state.value.step != PickerStep.Name) return false
        _state.update { it.copy(step = PickerStep.Pick, error = null) }
        return true
    }

    val canSubmit: Boolean
        get() {
            val state = _state.value
            if (state.submitting || state.selected.isEmpty()) return false
            return mode !is MemberPickerMode.Create || GroupName.isValid(state.name)
        }

    fun submit() {
        if (!canSubmit) return
        val state = _state.value
        _state.update { it.copy(submitting = true, error = null) }
        viewModelScope.launch {
            val outcome = CoreOutcome.action("updateGroup") {
                when (mode) {
                    MemberPickerMode.Create -> {
                        val name = state.name.trim()
                        val id = core.createGroup(name, state.selected)
                        // Publishes the new group to the friends list.
                        CoreOutcome.of("groups") { core.groups() }
                        MemberPickerResult.Created(id, name)
                    }
                    is MemberPickerMode.AddTo -> {
                        core.addGroupMembers(mode.groupId, state.selected)
                        CoreOutcome.of("groups") { core.groups() }
                        MemberPickerResult.Added
                    }
                }
            }
            when (outcome) {
                is CoreOutcome.Success -> {
                    _state.update { it.copy(submitting = false) }
                    _results.send(outcome.value)
                }
                is CoreOutcome.Failure -> _state.update { it.copy(submitting = false, error = outcome.error) }
            }
        }
    }
}
