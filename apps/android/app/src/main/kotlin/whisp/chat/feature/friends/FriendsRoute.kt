package whisp.chat.feature.friends

import whisp.chat.migration.MigrationNotice
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.clickable
import whisp.chat.R
import whisp.chat.ui.app.InViewEffect
import whisp.chat.ui.components.rememberWhispHaptics
import whisp.chat.core.Account
import whisp.chat.core.ConversationEncryption
import whisp.chat.core.Friend
import whisp.chat.core.GroupSummary
import whisp.chat.core.ReplayableFriend
import whisp.chat.data.message
import kotlinx.coroutines.flow.Flow
import whisp.chat.feature.safety.SafetyMessage
import whisp.chat.feature.safety.SafetyPrompts
import whisp.chat.feature.safety.SafetyUser
import whisp.chat.feature.safety.UserSafetyViewModel
import whisp.chat.feature.send.SendNotice
import whisp.chat.feature.viewer.ViewerItem
import whisp.chat.feature.send.SendTarget
import whisp.chat.ui.components.AvatarRing
import whisp.chat.ui.components.ConfirmDialog
import whisp.chat.ui.components.GroupAvatar

/** Where the friends list can take the user. */
data class FriendsNavigation(
    /** Opens the viewer on these whisps, oldest first, out of the avatar keyed by the source. */
    val onOpenWhisps: (List<ViewerItem>, String?) -> Unit,
    /** Opens the viewer for a friend's 2-minute replay batch. */
    val onOpenReplay: (Friend, ReplayableFriend, String?) -> Unit = { _, _, _ -> },
    val onSendTo: (Friend) -> Unit,
    val onSendToGroup: (GroupSummary) -> Unit,
    val onOpenGroup: (GroupSummary) -> Unit,
    val onGroupSettings: (GroupSummary) -> Unit,
    val onAddFriends: () -> Unit,
    val onNewGroup: () -> Unit,
    val onProfile: (Friend) -> Unit = {},
)

private sealed interface FriendsSheet {
    data class FriendMenu(val friend: Friend) : FriendsSheet

    data class ConfirmRemove(val friend: Friend) : FriendsSheet

    data class GroupMenu(val group: GroupSummary) : FriendsSheet

    data class ConfirmLeave(val group: GroupSummary) : FriendsSheet

    data class ConfirmReplay(val friend: Friend, val replayable: ReplayableFriend) : FriendsSheet
}

@Composable
fun FriendsRoute(
    viewModel: FriendsViewModel,
    safety: UserSafetyViewModel,
    account: Account,
    /** Background send results, shown here while the list is on screen. */
    sendNotices: Flow<SendNotice>,
    navigation: FriendsNavigation,
    /** What the Expo import has to say to this account ([MigrationNotice.signedIn]). */
    migrationNotices: List<MigrationNotice> = emptyList(),
    onDismissNotice: (MigrationNotice) -> Unit = {},
    /** Whether a friend's menu (the FriendProfile screen for analytics) is open. */
    onFriendProfileChange: (Boolean) -> Unit = {},
    hasSeenReplayPrompt: () -> Boolean = { true },
    onReplayPromptSeen: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    var sheet by remember { mutableStateOf<FriendsSheet?>(null) }
    val history = LocalHistoryNavigation.current
    val friendProfileOpen = sheet is FriendsSheet.FriendMenu || history?.isOpen == true
    LaunchedEffect(friendProfileOpen) { onFriendProfileChange(friendProfileOpen) }
    // Leaving the friends list (to the viewer, camera) with the sheet open.
    DisposableEffect(Unit) { onDispose { onFriendProfileChange(false) } }
    val openWhisps = { friend: Friend, source: String? ->
        // No Reply to someone who can't get whisps from you yet.
        val reply = SendTarget.Friend(friend.id, friend.name, friend.imageUrl).takeIf { friend.encryptionReady }
        val items = state.unreadFrom(friend.id).map {
            ViewerItem(
                it.deliveryId, it.senderId, it.senderName ?: friend.name,
                replyTo = reply, senderImageUrl = friend.imageUrl, receivedAtMillis = it.receivedAt.toEpochMilli(),
            )
        }
        if (items.isNotEmpty()) navigation.onOpenWhisps(items, source) else navigation.onSendTo(friend)
    }
    val openStranger = { senderId: String, name: String?, source: String ->
        // Not a friend: no Reply (a whisp to them would not be delivered).
        val items = state.unreadFrom(senderId).map {
            ViewerItem(it.deliveryId, it.senderId, it.senderName ?: name, receivedAtMillis = it.receivedAt.toEpochMilli())
        }
        if (items.isNotEmpty()) navigation.onOpenWhisps(items, source)
    }
    // Coming back from the viewer or another screen: pick up what changed meanwhile.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            snackbar.showSnackbar(
                when (message) {
                    is FriendsMessage.Removed -> resources.getString(R.string.friends_removed, message.name)
                    is FriendsMessage.LeftGroup -> resources.getString(R.string.group_left, message.name)
                    is FriendsMessage.Failed -> message.error.message(resources)
                },
            )
        }
    }
    val haptics = rememberWhispHaptics()
    // Off screen, the camera (or whichever page is in front) shows them.
    InViewEffect(sendNotices) {
        sendNotices.collect { notice ->
            // Paused, partly delivered or failed: each is a setback the user should feel (spec 8).
            haptics.reject()
            snackbar.showSnackbar(notice.message(resources))
        }
    }
    SafetyPrompts(safety) { message ->
        val text = when (message) {
            is SafetyMessage.Blocked -> resources.getString(R.string.safety_blocked, message.name)
            SafetyMessage.Reported -> resources.getString(R.string.report_sent)
        }
        snackbar.showSnackbar(text)
    }
    FriendsScreen(
        state = state,
        snackbarHostState = snackbar,
        actions = FriendsActions(
            onRefresh = viewModel::pullToRefresh,
            onQueryChange = viewModel::setQuery,
            onOpenWhisps = openWhisps,
            onHoldReplay = { friend, replayable ->
                if (hasSeenReplayPrompt()) {
                    haptics.confirm()
                    viewModel.armReplay(friend.id)
                } else {
                    sheet = FriendsSheet.ConfirmReplay(friend, replayable)
                }
            },
            onOpenReplay = { friend, replayable, source ->
                navigation.onOpenReplay(friend, replayable, source)
            },
            onOpenStranger = openStranger,
            onSendTo = navigation.onSendTo,
            onFriendMenu = { sheet = FriendsSheet.FriendMenu(it) },
            onOpenGroup = navigation.onOpenGroup,
            onGroupMenu = { sheet = FriendsSheet.GroupMenu(it) },
            onSendToGroup = navigation.onSendToGroup,
            onAddFriends = navigation.onAddFriends,
            onNewGroup = navigation.onNewGroup,
            onRetrySend = viewModel::retrySend,
            onRetryFriend = { viewModel.retryFriend(it.id) },
            onDismissSend = viewModel::dismissSend,
            onDismissNotice = onDismissNotice,
        ),
        notices = migrationNotices,
    )
    when (val current = sheet) {
        is FriendsSheet.FriendMenu -> FriendMenu(
            friend = current.friend,
            encryption = produceState<ConversationEncryption?>(null, current.friend.id) {
                value = viewModel.encryptionWith(current.friend.id)
            }.value,
            myId = account.id,
            onDismiss = { sheet = null },
            onView = if (current.friend.unreadCount > 0u) {
                {
                    sheet = null
                    openWhisps(current.friend, null)
                }
            } else {
                null
            },
            onSend = {
                sheet = null
                navigation.onSendTo(current.friend)
            },
            onHistory = {
                sheet = null
                history?.open(current.friend)
            },
            onProfile = {
                sheet = null
                navigation.onProfile(current.friend)
            },
            onRetry = if (AvatarRing.of(current.friend) == AvatarRing.Paused) {
                {
                    sheet = null
                    viewModel.retryFriend(current.friend.id)
                }
            } else {
                null
            },
            onRemove = { sheet = FriendsSheet.ConfirmRemove(current.friend) },
            onBlock = {
                sheet = null
                safety.requestBlock(SafetyUser(current.friend.id, current.friend.name))
            },
            onReport = {
                sheet = null
                safety.requestReport(SafetyUser(current.friend.id, current.friend.name))
            },
        )
        is FriendsSheet.ConfirmReplay -> AlertDialog(
            onDismissRequest = { sheet = null },
            title = {
                Text(
                    stringResource(
                        if (current.replayable.count > 1u) {
                            R.string.replay_prompt_title_many
                        } else {
                            R.string.replay_prompt_title_one
                        },
                        current.friend.name,
                    ),
                )
            },
            text = { Text(stringResource(R.string.replay_prompt_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        sheet = null
                        onReplayPromptSeen()
                        haptics.confirm()
                        viewModel.armReplay(current.friend.id)
                    },
                ) { Text(stringResource(R.string.replay_action)) }
            },
            dismissButton = {
                TextButton(onClick = { sheet = null }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
        is FriendsSheet.ConfirmRemove -> ConfirmDialog(
            icon = Icons.Rounded.PersonRemove,
            title = stringResource(R.string.friends_remove_title, current.friend.name),
            body = stringResource(R.string.friends_remove_body),
            confirmLabel = stringResource(R.string.friends_remove),
            onConfirm = {
                sheet = null
                viewModel.removeFriend(current.friend)
            },
            onDismiss = { sheet = null },
        )
        is FriendsSheet.GroupMenu -> GroupMenu(
            group = current.group,
            onDismiss = { sheet = null },
            onOpen = {
                sheet = null
                navigation.onOpenGroup(current.group)
            },
            onSend = {
                sheet = null
                navigation.onSendToGroup(current.group)
            },
            onSettings = {
                sheet = null
                navigation.onGroupSettings(current.group)
            },
            onLeave = { sheet = FriendsSheet.ConfirmLeave(current.group) },
        )
        is FriendsSheet.ConfirmLeave -> ConfirmDialog(
            icon = Icons.AutoMirrored.Rounded.ExitToApp,
            title = stringResource(R.string.group_leave_title, current.group.name),
            body = stringResource(R.string.group_leave_body),
            confirmLabel = stringResource(R.string.group_leave),
            onConfirm = {
                sheet = null
                viewModel.leaveGroup(current.group)
            },
            onDismiss = { sheet = null },
        )
        null -> Unit
    }
}

@Composable
private fun GroupMenu(
    group: GroupSummary,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onSend: () -> Unit,
    onSettings: () -> Unit,
    onLeave: () -> Unit,
) {
    // Opens straight to its full height: a short menu, never a half-open stop first.
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
            ListItem(
                leadingContent = { GroupAvatar(group.memberAvatars, size = 48.dp) },
                headlineContent = { Text(group.name, style = MaterialTheme.typography.titleLargeEmphasized) },
                supportingContent = {
                    Text(pluralStringResource(R.plurals.group_members, group.memberCount.toInt(), group.memberCount.toInt()))
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
            HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            SheetAction(Icons.Rounded.Groups, stringResource(R.string.group_open), onOpen)
            SheetAction(Icons.Rounded.PhotoCamera, stringResource(R.string.friends_send_whisp), onSend)
            SheetAction(Icons.Rounded.Settings, stringResource(R.string.group_settings), onSettings)
            SheetAction(Icons.AutoMirrored.Rounded.ExitToApp, stringResource(R.string.group_leave), onLeave, destructive = true)
        }
    }
}

@Composable
fun SheetAction(icon: ImageVector, label: String, onClick: () -> Unit, destructive: Boolean = false) {
    val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    ListItem(
        leadingContent = { Icon(icon, contentDescription = null, tint = color) },
        headlineContent = { Text(label, color = color) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier
            .clickable(onClick = onClick)
            .semantics { role = Role.Button },
    )
}
