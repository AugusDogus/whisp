package whisp.chat.feature.profile

import whisp.chat.observability.Observability
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import whisp.chat.core.BlockedUser
import whisp.chat.core.CoreException
import whisp.chat.core.DiscordProfile
import whisp.chat.core.Friend
import whisp.chat.core.GroupSummary
import whisp.chat.core.NotificationPreferences
import whisp.chat.core.ProfileRefresh
import whisp.chat.core.RegisteredDevice
import whisp.chat.core.SafetyStatus
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.data.UiError
import whisp.chat.data.friendSnapshots
import whisp.chat.data.groupSnapshots
import whisp.chat.data.outboxSnapshots
import whisp.chat.feature.send.OutboxSummary
import whisp.chat.feature.groups.Load

// ---------------------------------------------------------------- Profile

data class ProfileUiState(
    val profile: Load<DiscordProfile> = Load.Loading,
    val refreshing: Boolean = false,
    /** Null until known; only `AcceptanceRequired` shows the terms callout. */
    val safety: SafetyStatus? = null,
    val acceptingTerms: Boolean = false,
    val termsError: UiError? = null,
    val signingOut: Boolean = false,
    /** Friends, groups and the best running streak; null until the core has lists. */
    val stats: ProfileStats? = null,
    /** What the outbox holds; null while it is empty (no Sending row). */
    val outbox: OutboxSummary? = null,
    /** Server-backed preference: allow friends to replay your whisps once within 2 minutes. */
    val allowReplays: Boolean = true,
)

/** The numbers on Profile's tiles. */
data class ProfileStats(val friends: Int, val groups: Int, val bestStreak: Int) {
    companion object {
        fun of(friends: List<Friend>, groups: List<GroupSummary>) =
            ProfileStats(friends.size, groups.size, friends.maxOfOrNull { it.streak.toInt() } ?: 0)
    }
}

sealed interface ProfileMessage {
    data class Failed(val error: UiError) : ProfileMessage
}

class ProfileViewModel(
    private val core: WhispCoreInterface,
    private val userId: String,
    /** Every profile loaded or refreshed here, so your own color follows a new accent or avatar. */
    private val onProfile: (DiscordProfile) -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(ProfileUiState())
    val state: StateFlow<ProfileUiState> = _state.asStateFlow()

    private val _messages = Channel<ProfileMessage>(Channel.BUFFERED)
    val messages: Flow<ProfileMessage> = _messages.receiveAsFlow()

    private var staleRefreshDone = false
    private var lastPreferences: NotificationPreferences? = null
    private var savingReplays = false

    init {
        load()
        loadSafety()
        loadPreferences()
        viewModelScope.launch {
            combine(core.friendSnapshots(), core.groupSnapshots(), ProfileStats::of)
                .collect { stats -> _state.update { it.copy(stats = stats) } }
        }
        viewModelScope.launch {
            core.outboxSnapshots().collect { items ->
                _state.update { it.copy(outbox = items.takeIf { list -> list.isNotEmpty() }?.let(OutboxSummary::of)) }
            }
        }
    }

    fun loadPreferences() {
        viewModelScope.launch {
            when (val outcome = CoreOutcome.of("notificationPreferences") { core.notificationPreferences() }) {
                is CoreOutcome.Success -> {
                    lastPreferences = outcome.value
                    _state.update { it.copy(allowReplays = outcome.value.allowReplays) }
                }
                is CoreOutcome.Failure -> Unit
            }
        }
    }

    fun setAllowReplays(enabled: Boolean) {
        val current = lastPreferences ?: NotificationPreferences(
            messages = true,
            friendActivity = true,
            allowReplays = _state.value.allowReplays,
        )
        val next = current.copy(allowReplays = enabled)
        lastPreferences = next
        _state.update { it.copy(allowReplays = enabled) }
        if (savingReplays) return
        savingReplays = true
        viewModelScope.launch {
            var accepted = current
            try {
                while (true) {
                    val target = lastPreferences ?: accepted
                    if (target == accepted) break
                    when (val outcome = CoreOutcome.action("setNotificationPreferences") { core.setNotificationPreferences(target) }) {
                        is CoreOutcome.Success -> accepted = target
                        is CoreOutcome.Failure -> {
                            lastPreferences = accepted
                            _state.update { it.copy(allowReplays = accepted.allowReplays) }
                            _messages.send(ProfileMessage.Failed(outcome.error))
                            return@launch
                        }
                    }
                }
            } finally {
                savingReplays = false
            }
        }
    }

    fun load() {
        viewModelScope.launch {
            when (val outcome = CoreOutcome.of("discordProfile") { core.discordProfile(userId) }) {
                is CoreOutcome.Success -> {
                    _state.update { it.copy(profile = Load.Loaded(outcome.value)) }
                    onProfile(outcome.value)
                    // Once per screen visit, while showing the saved profile.
                    if (outcome.value.needsRefresh && !staleRefreshDone) {
                        staleRefreshDone = true
                        refresh(ProfileRefresh.IF_STALE, quiet = true)
                    }
                }
                is CoreOutcome.Failure -> _state.update {
                    if (it.profile is Load.Loaded) it else it.copy(profile = Load.Failed(outcome.error))
                }
            }
        }
    }

    /** "Refresh from Discord". Failures leave the saved profile in place. */
    fun refresh(mode: ProfileRefresh = ProfileRefresh.FORCE, quiet: Boolean = false) {
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            val outcome = CoreOutcome.action("refreshDiscordProfile") { core.refreshDiscordProfile(userId, mode) }
            _state.update { current ->
                when (outcome) {
                    is CoreOutcome.Success -> current.copy(profile = Load.Loaded(outcome.value), refreshing = false)
                    is CoreOutcome.Failure -> current.copy(refreshing = false)
                }
            }
            if (outcome is CoreOutcome.Success) onProfile(outcome.value)
            if (outcome is CoreOutcome.Failure && !quiet) _messages.send(ProfileMessage.Failed(outcome.error))
        }
    }

    fun loadSafety() {
        viewModelScope.launch {
            val outcome = CoreOutcome.of("safetyStatus") { core.safetyStatus() }
            if (outcome is CoreOutcome.Success) _state.update { it.copy(safety = outcome.value) }
        }
    }

    fun acceptTerms() {
        if (_state.value.acceptingTerms) return
        _state.update { it.copy(acceptingTerms = true, termsError = null) }
        viewModelScope.launch {
            when (val outcome = CoreOutcome.action("acceptContentPolicy") { core.acceptContentPolicy() }) {
                is CoreOutcome.Success -> {
                    _state.update { it.copy(acceptingTerms = false) }
                    loadSafety()
                }
                is CoreOutcome.Failure -> _state.update { it.copy(acceptingTerms = false, termsError = outcome.error) }
            }
        }
    }

    /** On success the session listener swaps the whole graph to sign-in. */
    fun signOut() {
        if (_state.value.signingOut) return
        _state.update { it.copy(signingOut = true) }
        viewModelScope.launch {
            val outcome = CoreOutcome.action("signOut") { core.signOut() }
            if (outcome is CoreOutcome.Failure) {
                _state.update { it.copy(signingOut = false) }
                _messages.send(ProfileMessage.Failed(outcome.error))
            }
        }
    }
}

// ---------------------------------------------------------------- Account

sealed interface DeleteState {
    data object Idle : DeleteState

    data object Deleting : DeleteState

    data class Failed(val error: UiError) : DeleteState
}

/**
 * Account deletion (Expo `account.tsx`). whisp-core deletes on the server first and
 * wipes this install only after it confirms, then publishes `SignedOut`.
 */
class AccountViewModel(
    private val core: WhispCoreInterface,
    /** Releases this install's push token first, best effort. */
    private val beforeDelete: suspend () -> Unit = {},
) : ViewModel() {
    private val _delete = MutableStateFlow<DeleteState>(DeleteState.Idle)
    val delete: StateFlow<DeleteState> = _delete.asStateFlow()

    fun deleteAccount() {
        if (_delete.value == DeleteState.Deleting) return
        _delete.value = DeleteState.Deleting
        viewModelScope.launch {
            beforeDelete()
            when (val outcome = CoreOutcome.action("deleteAccount") { core.deleteAccount() }) {
                is CoreOutcome.Success -> Unit // SignedOut replaces the graph.
                is CoreOutcome.Failure -> _delete.value = DeleteState.Failed(outcome.error)
            }
        }
    }
}

// ---------------------------------------------------------------- Devices

data class DevicesUiState(
    val devices: Load<List<RegisteredDevice>> = Load.Loading,
    val removing: String? = null,
)

sealed interface DevicesMessage {
    data class Removed(val name: String?) : DevicesMessage

    data class Failed(val error: UiError) : DevicesMessage
}

/** Mirrors Expo `devices.tsx`: this install is registered first, then listed with the others. */
class DevicesViewModel(private val core: WhispCoreInterface) : ViewModel() {
    private val _state = MutableStateFlow(DevicesUiState())
    val state: StateFlow<DevicesUiState> = _state.asStateFlow()

    private val _messages = Channel<DevicesMessage>(Channel.BUFFERED)
    val messages: Flow<DevicesMessage> = _messages.receiveAsFlow()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            val outcome = CoreOutcome.of("devices") {
                core.prepareDevice()
                core.devices()
            }
            _state.update {
                when (outcome) {
                    is CoreOutcome.Success -> it.copy(devices = Load.Loaded(outcome.value))
                    is CoreOutcome.Failure -> if (it.devices is Load.Loaded) it else it.copy(devices = Load.Failed(outcome.error))
                }
            }
        }
    }

    fun revoke(device: RegisteredDevice) {
        if (device.isCurrent || _state.value.removing != null) return
        _state.update { it.copy(removing = device.id) }
        viewModelScope.launch {
            val outcome = CoreOutcome.action("revokeDevice") { core.revokeDevice(device.id) }
            _state.update { current ->
                val list = (current.devices as? Load.Loaded)?.value
                current.copy(
                    removing = null,
                    devices = if (outcome is CoreOutcome.Success && list != null) {
                        Load.Loaded(list.filterNot { it.id == device.id })
                    } else {
                        current.devices
                    },
                )
            }
            _messages.send(
                when (outcome) {
                    is CoreOutcome.Success -> DevicesMessage.Removed(device.name)
                    is CoreOutcome.Failure -> DevicesMessage.Failed(outcome.error)
                },
            )
        }
    }
}

// ---------------------------------------------------------------- Encryption recovery

sealed interface EncryptionResetState {
    data object Idle : EncryptionResetState

    data object Previewing : EncryptionResetState

    /** Waiting for the user: [unsentWhisps] will be deleted if they confirm. */
    data class Confirm(val deviceId: String?, val unsentWhisps: Int) : EncryptionResetState

    data object Resetting : EncryptionResetState

    data object Done : EncryptionResetState

    /** The device's encryption changed between preview and confirm: nothing was reset. */
    data object Changed : EncryptionResetState

    data class Failed(val error: UiError) : EncryptionResetState
}

/**
 * Two-step reset (Expo `encryption-recovery.tsx`): preview what would be discarded,
 * then reset only the previewed device. whisp-core refuses (AccountChanged) if the
 * device changed in between.
 */
class EncryptionRecoveryViewModel(private val core: WhispCoreInterface) : ViewModel() {
    private val _state = MutableStateFlow<EncryptionResetState>(EncryptionResetState.Idle)
    val state: StateFlow<EncryptionResetState> = _state.asStateFlow()

    fun start() {
        if (_state.value == EncryptionResetState.Previewing || _state.value == EncryptionResetState.Resetting) return
        _state.value = EncryptionResetState.Previewing
        viewModelScope.launch {
            _state.value = when (val outcome = CoreOutcome.of("encryptionResetPreview") { core.encryptionResetPreview() }) {
                is CoreOutcome.Success -> EncryptionResetState.Confirm(outcome.value.deviceId, outcome.value.unsentWhisps.toInt())
                is CoreOutcome.Failure -> EncryptionResetState.Failed(outcome.error)
            }
        }
    }

    fun confirm() {
        val confirm = _state.value as? EncryptionResetState.Confirm ?: return
        _state.value = EncryptionResetState.Resetting
        viewModelScope.launch {
            _state.value = try {
                core.resetEncryption(confirm.deviceId)
                EncryptionResetState.Done
            } catch (e: CoreException.AccountChanged) {
                EncryptionResetState.Changed
            } catch (e: CoreException) {
                Observability.actionFailed(e, "reset encryption")
                EncryptionResetState.Failed(UiError.from(e))
            }
        }
    }

    fun cancel() {
        if (_state.value is EncryptionResetState.Confirm) _state.value = EncryptionResetState.Idle
    }
}

// ---------------------------------------------------------------- Blocked accounts

data class BlockedUiState(
    val users: Load<List<BlockedUser>> = Load.Loading,
    val unblocking: String? = null,
    val refreshing: Boolean = false,
)

/** Mirrors Expo `blocked-accounts.tsx`. Unblocking does not restore the friendship. */
class BlockedAccountsViewModel(private val core: WhispCoreInterface) : ViewModel() {
    private val _state = MutableStateFlow(BlockedUiState())
    val state: StateFlow<BlockedUiState> = _state.asStateFlow()

    private val _messages = Channel<Result<BlockedUser>>(Channel.BUFFERED)

    /** Success carries who was unblocked (to offer Undo); failure is a [UiErrorException]. */
    val messages: Flow<Result<BlockedUser>> = _messages.receiveAsFlow()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            val outcome = CoreOutcome.of("blockedUsers") { core.blockedUsers() }
            _state.update {
                when (outcome) {
                    is CoreOutcome.Success -> it.copy(users = Load.Loaded(outcome.value))
                    is CoreOutcome.Failure -> if (it.users is Load.Loaded) it else it.copy(users = Load.Failed(outcome.error))
                }
            }
        }
    }

    fun unblock(user: BlockedUser) {
        if (_state.value.unblocking != null) return
        _state.update { it.copy(unblocking = user.id) }
        viewModelScope.launch {
            val outcome = CoreOutcome.action("unblockUser") { core.unblockUser(user.id) }
            _state.update { current ->
                val list = (current.users as? Load.Loaded)?.value
                current.copy(
                    unblocking = null,
                    users = if (outcome is CoreOutcome.Success && list != null) Load.Loaded(list - user) else current.users,
                )
            }
            _messages.send(
                when (outcome) {
                    is CoreOutcome.Success -> Result.success(user)
                    is CoreOutcome.Failure -> Result.failure(UiErrorException(outcome.error))
                },
            )
        }
    }

    /** "Undo" right after unblocking: blocks them again and puts them back in the list. */
    fun undoUnblock(user: BlockedUser) {
        viewModelScope.launch {
            when (val outcome = CoreOutcome.action("blockUser") { core.blockUser(user.id) }) {
                is CoreOutcome.Success -> _state.update { current ->
                    val list = (current.users as? Load.Loaded)?.value
                    if (list == null || user in list) current else current.copy(users = Load.Loaded(list + user))
                }
                is CoreOutcome.Failure -> _messages.send(Result.failure(UiErrorException(outcome.error)))
            }
        }
    }

    /** Pull to refresh. */
    fun refresh() {
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            val outcome = CoreOutcome.of("blockedUsers") { core.blockedUsers() }
            _state.update {
                when (outcome) {
                    is CoreOutcome.Success -> it.copy(users = Load.Loaded(outcome.value), refreshing = false)
                    is CoreOutcome.Failure -> it.copy(refreshing = false)
                }
            }
            if (outcome is CoreOutcome.Failure) _messages.send(Result.failure(UiErrorException(outcome.error)))
        }
    }
}

/** Carries a [UiError] through a [Result]. */
class UiErrorException(val error: UiError) : Exception()

// ---------------------------------------------------------------- Notifications

data class NotificationsUiState(
    val preferences: Load<NotificationPreferences> = Load.Loading,
    val saving: Boolean = false,
    val error: UiError? = null,
)

/** Mirrors Expo `notification-settings.tsx`: optimistic toggles, reverted on failure. */
class NotificationSettingsViewModel(private val core: WhispCoreInterface) : ViewModel() {
    private val _state = MutableStateFlow(NotificationsUiState())
    val state: StateFlow<NotificationsUiState> = _state.asStateFlow()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            val outcome = CoreOutcome.of("notificationPreferences") { core.notificationPreferences() }
            _state.update {
                when (outcome) {
                    is CoreOutcome.Success -> it.copy(preferences = Load.Loaded(outcome.value), error = null)
                    is CoreOutcome.Failure -> it.copy(preferences = Load.Failed(outcome.error))
                }
            }
        }
    }

    fun setMessages(enabled: Boolean) = update { it.copy(messages = enabled) }

    fun setFriendActivity(enabled: Boolean) = update { it.copy(friendActivity = enabled) }

    private fun update(transform: (NotificationPreferences) -> NotificationPreferences) {
        val current = (_state.value.preferences as? Load.Loaded)?.value ?: return
        val saving = _state.value.saving
        _state.update { it.copy(preferences = Load.Loaded(transform(current)), saving = true, error = null) }
        // A save in flight picks this choice up when it finishes.
        if (!saving) viewModelScope.launch { save(current) }
    }

    /** Saves until the server has the latest choice. A failure goes back to what it last accepted. */
    private suspend fun save(accepted: NotificationPreferences) {
        var saved = accepted
        while (true) {
            val next = (_state.value.preferences as? Load.Loaded)?.value ?: saved
            if (next == saved) break
            when (val outcome = CoreOutcome.action("setNotificationPreferences") { core.setNotificationPreferences(next) }) {
                is CoreOutcome.Success -> saved = next
                is CoreOutcome.Failure -> {
                    _state.update { it.copy(saving = false, preferences = Load.Loaded(saved), error = outcome.error) }
                    return
                }
            }
        }
        _state.update { it.copy(saving = false) }
    }
}
