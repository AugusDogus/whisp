package whisp.chat.feature.friends

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import whisp.chat.R
import whisp.chat.core.ConversationEncryption
import whisp.chat.core.ConversationTarget
import whisp.chat.core.DiscordProfile
import whisp.chat.core.Friend
import whisp.chat.core.InboxItem
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.data.UiError
import whisp.chat.data.friendSnapshots
import whisp.chat.data.inboxSnapshots
import whisp.chat.data.message
import whisp.chat.feature.groups.Load
import whisp.chat.feature.profile.DiscordProfileCard
import whisp.chat.feature.profile.SettingsRow
import whisp.chat.feature.profile.SettingsScaffold
import whisp.chat.feature.safety.SafetyMessage
import whisp.chat.feature.safety.SafetyPrompts
import whisp.chat.feature.safety.SafetyUser
import whisp.chat.feature.safety.UserSafetyViewModel
import whisp.chat.ui.components.AvatarRing
import whisp.chat.ui.components.ConfirmDialog
import whisp.chat.ui.components.EncryptionRow
import whisp.chat.ui.components.StreakBadge
import java.time.Instant

data class FriendProfileUiState(
    val profile: Load<DiscordProfile> = Load.Loading,
    /** Their friend row; null once they are no longer a friend (or before the list arrives). */
    val friend: Friend? = null,
    /** Their unread direct whisps, oldest first. */
    val unread: List<InboxItem> = emptyList(),
    val encryption: ConversationEncryption? = null,
    val removing: Boolean = false,
)

sealed interface FriendProfileMessage {
    data object Removed : FriendProfileMessage

    data class Failed(val error: UiError) : FriendProfileMessage
}

/** A friend's profile: their Discord card, where things stand, and what you can do. */
class FriendProfileViewModel(private val core: WhispCoreInterface, private val userId: String) : ViewModel() {
    private val _state = MutableStateFlow(FriendProfileUiState())
    val state: StateFlow<FriendProfileUiState> = _state.asStateFlow()

    private val _messages = Channel<FriendProfileMessage>(Channel.BUFFERED)
    val messages: Flow<FriendProfileMessage> = _messages.receiveAsFlow()

    init {
        viewModelScope.launch {
            core.friendSnapshots().collect { rows -> _state.update { it.copy(friend = rows.firstOrNull { f -> f.id == userId }) } }
        }
        viewModelScope.launch {
            core.inboxSnapshots().collect { items ->
                _state.update { state ->
                    state.copy(unread = items.filter { it.senderId == userId && it.groupId == null }.sortedBy { it.receivedAt })
                }
            }
        }
        viewModelScope.launch {
            val outcome = CoreOutcome.of("discordProfile") { core.discordProfile(userId) }
            _state.update {
                when (outcome) {
                    is CoreOutcome.Success -> it.copy(profile = Load.Loaded(outcome.value))
                    is CoreOutcome.Failure -> it.copy(profile = Load.Failed(outcome.error))
                }
            }
        }
        viewModelScope.launch {
            val outcome = CoreOutcome.of("conversationEncryption") { core.conversationEncryption(ConversationTarget.Direct(userId)) }
            if (outcome is CoreOutcome.Success) _state.update { it.copy(encryption = outcome.value) }
        }
    }

    fun remove() {
        if (_state.value.removing) return
        _state.update { it.copy(removing = true) }
        viewModelScope.launch {
            val outcome = CoreOutcome.action("removeFriend") { core.removeFriend(userId) }
            _state.update { it.copy(removing = false) }
            _messages.send(
                when (outcome) {
                    is CoreOutcome.Success -> FriendProfileMessage.Removed
                    is CoreOutcome.Failure -> FriendProfileMessage.Failed(outcome.error)
                },
            )
        }
    }
}

@Composable
fun FriendProfileRoute(
    viewModel: FriendProfileViewModel,
    safety: UserSafetyViewModel,
    userId: String,
    name: String,
    myId: String,
    onBack: () -> Unit,
    onOpenWhisps: (List<InboxItem>, Friend?) -> Unit,
    onSend: () -> Unit,
    /** They are no longer a friend (removed or blocked): leave their profile. */
    onGone: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            when (message) {
                FriendProfileMessage.Removed -> onGone()
                is FriendProfileMessage.Failed -> snackbar.showSnackbar(message.error.message(resources))
            }
        }
    }
    SafetyPrompts(safety) { message ->
        when (message) {
            is SafetyMessage.Blocked -> onGone()
            SafetyMessage.Reported -> snackbar.showSnackbar(resources.getString(R.string.report_sent))
        }
    }
    FriendProfileScreen(
        state = state,
        userId = userId,
        name = name,
        myId = myId,
        snackbarHostState = snackbar,
        onBack = onBack,
        onOpenWhisps = { onOpenWhisps(state.unread, state.friend) },
        onSend = onSend,
        onDiscord = state.friend?.discordId?.let { id ->
            { context.startActivity(Intent(Intent.ACTION_VIEW, "https://discord.com/users/$id".toUri())) }
        },
        onRemove = viewModel::remove,
        onReport = { safety.requestReport(SafetyUser(userId, state.friend?.name ?: name)) },
        onBlock = { safety.requestBlock(SafetyUser(userId, state.friend?.name ?: name)) },
    )
}

@Composable
fun FriendProfileScreen(
    state: FriendProfileUiState,
    userId: String,
    name: String,
    myId: String,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onOpenWhisps: () -> Unit,
    onSend: () -> Unit,
    onDiscord: (() -> Unit)?,
    onRemove: () -> Unit,
    onReport: () -> Unit,
    onBlock: () -> Unit,
    now: Instant = Instant.now(),
) {
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    val friend = state.friend
    val shownName = (state.profile as? Load.Loaded)?.value?.name ?: friend?.name ?: name
    SettingsScaffold(shownName, onBack, snackbarHostState) {
        item(key = "card") {
            DiscordProfileCard(
                profile = (state.profile as? Load.Loaded)?.value,
                id = userId,
                fallbackName = friend?.name ?: name,
                fallbackImageUrl = friend?.imageUrl,
                fallbackUsername = null,
            ) {
                FriendSummary(friend?.showingUnread(state.unread.lastOrNull()), now)
                FriendActions(state.unread.size, onOpenWhisps, onSend, onDiscord)
            }
        }
        state.encryption?.let { encryption ->
            item(key = "encryption") {
                EncryptionRow(
                    encryption,
                    nameOf = { id -> (friend?.name ?: name).takeIf { id == userId } },
                    myId = myId,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        }
        item(key = "remove") {
            Box(Modifier.padding(top = 20.dp)) {
                SettingsRow(Icons.Rounded.PersonRemove, stringResource(R.string.friends_remove), 0, 3, { confirmRemove = true }, destructive = true)
            }
        }
        item(key = "report") { SettingsRow(Icons.Rounded.Flag, stringResource(R.string.report_action), 1, 3, onReport) }
        item(key = "block") { SettingsRow(Icons.Rounded.Block, stringResource(R.string.safety_block), 2, 3, onBlock, destructive = true) }
    }
    if (confirmRemove) {
        ConfirmDialog(
            icon = Icons.Rounded.PersonRemove,
            title = stringResource(R.string.friends_remove_title, friend?.name ?: name),
            body = stringResource(R.string.friends_remove_body),
            confirmLabel = stringResource(R.string.friends_remove),
            onConfirm = {
                confirmRemove = false
                onRemove()
            },
            onDismiss = { confirmRemove = false },
        )
    }
}

/** Their streak, then where things stand between you, in the row grammar. */
@Composable
private fun FriendSummary(friend: Friend?, now: Instant) {
    friend ?: return
    androidx.compose.foundation.layout.Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
    ) {
        if (friend.streak > 0u) StreakBadge(friend.streak, friend.streakHoursLeft(now).takeIf { friend.streakAtRisk(now) })
        ActivityLine(friend.activity, now, needsUpdate = AvatarRing.of(friend) == AvatarRing.NeedsUpdate)
    }
}

/** Open what waits (or send one), with Discord beside it. */
@Composable
private fun FriendActions(unread: Int, onOpenWhisps: () -> Unit, onSend: () -> Unit, onDiscord: (() -> Unit)?) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 20.dp),
    ) {
        Button(
            onClick = if (unread > 0) onOpenWhisps else onSend,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.weight(1f).widthIn(max = 360.dp).heightIn(min = 48.dp),
        ) {
            Icon(if (unread > 0) Icons.Rounded.Visibility else Icons.Rounded.PhotoCamera, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Text(
                if (unread > 0) pluralStringResource(R.plurals.friend_profile_open, unread, unread) else stringResource(R.string.friends_send_whisp),
                modifier = Modifier.padding(start = ButtonDefaults.IconSpacing),
            )
        }
        if (onDiscord != null) {
            FilledTonalIconButton(onClick = onDiscord, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp)) {
                Icon(painterResource(R.drawable.ic_discord), contentDescription = stringResource(R.string.friends_discord_profile), modifier = Modifier.size(22.dp))
            }
        }
    }
}
