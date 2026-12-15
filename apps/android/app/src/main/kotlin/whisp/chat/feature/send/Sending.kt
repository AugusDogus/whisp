package whisp.chat.feature.send

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
import whisp.chat.core.Friend
import whisp.chat.core.GroupMemberAvatar
import whisp.chat.core.GroupSummary
import whisp.chat.core.MediaKind
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxStatus
import whisp.chat.core.RecipientStatus
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.data.FailureCopy
import whisp.chat.data.UiError
import whisp.chat.data.friendSnapshots
import whisp.chat.data.groupSnapshots
import whisp.chat.data.message
import whisp.chat.data.outboxSnapshots
import whisp.chat.feature.profile.SettingsScaffold
import whisp.chat.ui.components.AvatarRing
import whisp.chat.ui.components.GroupEmberAvatar
import whisp.chat.ui.components.PersonEmberAvatar
import whisp.chat.ui.components.StatusPane
import whisp.chat.ui.components.relativeToNow
import java.time.Instant

/**
 * What in the outbox still needs the person: sends in flight, paused ones,
 * failures. Delivered sends are history and are not counted.
 */
data class OutboxSummary(val sending: Int, val paused: Int, val failed: Int) {
    val settled: Boolean get() = sending + paused + failed == 0

    /** "2 sending, 1 paused", or "All sent". */
    fun text(resources: Resources): String {
        val parts = listOfNotNull(
            sending.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.sending_count_sending, it, it) },
            paused.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.sending_count_paused, it, it) },
            failed.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.sending_count_failed, it, it) },
        )
        return if (parts.isEmpty()) resources.getString(R.string.sending_all_sent) else parts.joinToString(", ")
    }

    companion object {
        fun of(outbox: List<OutboxItem>) = OutboxSummary(
            sending = outbox.count { it.status is OutboxStatus.Sending },
            paused = outbox.count { it.status is OutboxStatus.Blocked },
            failed = outbox.count { it.status is OutboxStatus.Failed },
        )
    }
}

data class SendingUiState(
    val items: List<OutboxItem> = emptyList(),
    val friends: List<Friend> = emptyList(),
    val groups: List<GroupSummary> = emptyList(),
) {
    fun nameOf(userId: String): String? = friends.firstOrNull { it.id == userId }?.name
}

/** Whisps queued on this phone: their progress, Retry for paused ones, Dismiss for finished ones. */
class SendingViewModel(private val core: WhispCoreInterface, private val sends: SendScheduling) : ViewModel() {
    private val _state = MutableStateFlow(SendingUiState())
    val state: StateFlow<SendingUiState> = _state.asStateFlow()

    private val _failures = Channel<UiError>(Channel.BUFFERED)
    val failures: Flow<UiError> = _failures.receiveAsFlow()

    init {
        viewModelScope.launch { core.outboxSnapshots().collect { items -> _state.update { it.copy(items = items) } } }
        viewModelScope.launch { core.friendSnapshots().collect { rows -> _state.update { it.copy(friends = rows) } } }
        viewModelScope.launch { core.groupSnapshots().collect { rows -> _state.update { it.copy(groups = rows) } } }
        viewModelScope.launch {
            // The listeners above publish only on change: start from what the core has now.
            (CoreOutcome.of("outbox") { core.outbox() } as? CoreOutcome.Success)?.value?.let { items ->
                _state.update { if (it.items.isEmpty()) it.copy(items = items) else it }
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
            val outcome = CoreOutcome.action("updateSend", block)
            if (outcome is CoreOutcome.Failure) _failures.send(outcome.error)
        }
    }
}

@Composable
fun SendingRoute(viewModel: SendingViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    LaunchedEffect(viewModel) { viewModel.failures.collect { snackbar.showSnackbar(it.message(resources)) } }
    SendingScreen(state, snackbar, onBack, viewModel::retry, viewModel::dismiss)
}

@Composable
fun SendingScreen(
    state: SendingUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onRetry: (String) -> Unit,
    onDismiss: (String) -> Unit,
    now: Instant = Instant.now(),
) {
    SettingsScaffold(stringResource(R.string.sending_title), onBack, snackbarHostState) {
        if (state.items.isEmpty()) {
            item(key = "empty") {
                StatusPane(
                    icon = Icons.AutoMirrored.Rounded.Send,
                    title = stringResource(R.string.sending_empty_title),
                    body = stringResource(R.string.sending_empty_body),
                    modifier = Modifier.padding(top = 48.dp),
                )
            }
        } else {
            itemsIndexed(state.items, key = { _, item -> item.jobId }) { index, item ->
                SendingRow(item, state, index, state.items.size, now, onRetry, onDismiss)
            }
        }
    }
}

@Composable
private fun SendingRow(
    item: OutboxItem,
    state: SendingUiState,
    index: Int,
    count: Int,
    now: Instant,
    onRetry: (String) -> Unit,
    onDismiss: (String) -> Unit,
) {
    val resources = LocalResources.current
    val recipients = recipientsOf(item, state)
    val status = item.statusText(resources, state::nameOf)
    val failed = item.status is OutboxStatus.Failed
    SegmentedListItem(
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface),
        leadingContent = { SendingFace(item, state) },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // The glyph sits on the first line; the full status always shows (content contract 6).
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.padding(top = 2.dp)) { SendingGlyph(item.status) }
                    Text(
                        status,
                        color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                val canRetry = item.status is OutboxStatus.Blocked
                val canDismiss = item.status is OutboxStatus.Sent || failed
                if (canRetry || canDismiss) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (canRetry) {
                            FilledTonalButton(onClick = { onRetry(item.jobId) }, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(R.string.outbox_retry))
                            }
                        }
                        if (canDismiss) {
                            OutlinedButton(onClick = { onDismiss(item.jobId) }, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(R.string.outbox_dismiss))
                            }
                        }
                    }
                }
            }
        },
        trailingContent = {
            Text(item.createdAt.relativeToNow(now), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        },
    ) {
        Text(
            stringResource(if (item.mediaKind == MediaKind.VIDEO) R.string.sending_video_to else R.string.sending_photo_to, recipients),
            style = MaterialTheme.typography.titleMediumEmphasized,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SendingFace(item: OutboxItem, state: SendingUiState) {
    val ring = when (val status = item.status) {
        is OutboxStatus.Sending -> AvatarRing.Sending(retrying = status.lastError != null)
        is OutboxStatus.Blocked -> AvatarRing.Paused
        is OutboxStatus.Failed -> AvatarRing.Failed
        OutboxStatus.Sent -> AvatarRing.None
    }
    val group = item.groupId?.let { id -> state.groups.firstOrNull { it.id == id } }
    if (group != null) {
        GroupEmberAvatar(group.name, group.memberAvatars, ring, size = 44.dp)
    } else if (item.groupId != null) {
        GroupEmberAvatar("", emptyList<GroupMemberAvatar>(), ring, size = 44.dp)
    } else {
        val first = item.recipientIds.firstOrNull().orEmpty()
        val friend = state.friends.firstOrNull { it.id == first }
        PersonEmberAvatar(friend?.name ?: stringResource(R.string.inbox_unknown_sender), first, friend?.imageUrl, ring, size = 44.dp)
    }
}

@Composable
private fun SendingGlyph(status: OutboxStatus) {
    val modifier = Modifier.size(16.dp)
    when (status) {
        is OutboxStatus.Sending -> LoadingIndicator(Modifier.size(20.dp))
        OutboxStatus.Sent -> Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
        is OutboxStatus.Blocked -> Icon(Icons.Rounded.PauseCircle, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
        is OutboxStatus.Failed -> Icon(Icons.Rounded.Error, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = modifier)
    }
}

/** "climbing crew", "maya", "maya, theo" or "maya and 2 others". */
@Composable
private fun recipientsOf(item: OutboxItem, state: SendingUiState): String {
    val resources = LocalResources.current
    item.groupId?.let { id -> return state.groups.firstOrNull { it.id == id }?.name ?: resources.getString(R.string.inbox_unknown_sender) }
    val names = item.recipientIds.map { state.nameOf(it) ?: resources.getString(R.string.inbox_unknown_sender) }
    return RecipientNames.text(resources, names)
}

/** Where a send stands, in the shared grammar: "Sending…", "Waiting to retry…", "Delivered", failure copy. */
fun OutboxItem.statusText(resources: Resources, nameOf: (String) -> String?): String = when (val status = status) {
    is OutboxStatus.Sending -> status.lastFailure?.let { FailureCopy.send(resources, it, paused = false) }
        ?: resources.getString(if (status.lastError != null) R.string.outbox_retrying else R.string.activity_sending)
    OutboxStatus.Sent -> {
        val skipped = recipients.filter { it.status == RecipientStatus.SKIPPED }.map { it.userId }
        if (skipped.isEmpty()) {
            resources.getString(R.string.sending_delivered)
        } else {
            resources.getString(R.string.sending_delivered_partly, FailureCopy.needsUpdate(resources, FailureCopy.knownNames(skipped, nameOf)))
        }
    }
    is OutboxStatus.Blocked -> FailureCopy.send(resources, status.failure, paused = true, names = FailureCopy.knownNames(recipientIds, nameOf))
    is OutboxStatus.Failed -> FailureCopy.send(resources, status.failure, paused = false, names = FailureCopy.knownNames(recipientIds, nameOf))
}
