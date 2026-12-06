package whisp.chat.feature.send

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import whisp.chat.R
import androidx.core.net.toUri
import whisp.chat.core.Friend
import whisp.chat.core.GroupSummary
import whisp.chat.ui.components.GroupAvatar
import whisp.chat.ui.components.sectionHeader
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.rounded.Gavel
import whisp.chat.data.message
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.components.ErrorPane
import whisp.chat.ui.components.StatusPane

/** Content of the "Send to" bottom sheet: search, picked friends, the list, and the send button. */
@Composable
fun ColumnScope.SendSheetContent(
    picker: RecipientPicker,
    onQueryChange: (String) -> Unit,
    onToggle: (String) -> Unit,
    onToggleGroup: (String) -> Unit,
    onRetryFriends: () -> Unit,
    onSend: () -> Unit,
) {
    Text(
        text = stringResource(R.string.send_title),
        style = MaterialTheme.typography.headlineSmallEmphasized,
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .semantics { heading() },
    )
    Spacer(Modifier.height(16.dp))
    SearchField(
        query = picker.query,
        onQueryChange = onQueryChange,
        enabled = picker.friends is FriendsState.Loaded,
    )
    SelectedChips(
        friends = picker.selectedFriends,
        group = picker.selectedGroup,
        onRemove = onToggle,
        onRemoveGroup = onToggleGroup,
    )
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth(),
    ) {
        when (val friends = picker.friends) {
            FriendsState.Loading -> LoadingIndicator(Modifier.align(Alignment.Center).size(64.dp))
            is FriendsState.Failed -> ErrorPane(
                title = stringResource(R.string.send_friends_failed),
                error = friends.error,
                onRetry = onRetryFriends,
                modifier = Modifier.align(Alignment.Center),
            )
            is FriendsState.Loaded -> when {
                friends.friends.isEmpty() -> StatusPane(
                    icon = Icons.Rounded.Group,
                    title = stringResource(R.string.send_no_friends_title),
                    body = stringResource(R.string.send_no_friends_body),
                    modifier = Modifier.align(Alignment.Center),
                )
                picker.visibleFriends.isEmpty() && picker.visibleGroups.isEmpty() -> Text(
                    text = stringResource(R.string.send_no_matches, picker.query.trim()),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(32.dp),
                )
                else -> FriendList(
                    friends = picker.visibleFriends,
                    groups = picker.visibleGroups,
                    selectedIds = picker.selectedIds,
                    selectedGroupId = picker.selectedGroupId,
                    onToggle = onToggle,
                    onToggleGroup = onToggleGroup,
                )
            }
        }
    }
    SendBar(picker = picker, onSend = onSend)
}

@Composable
private fun SearchField(query: String, onQueryChange: (String) -> Unit, enabled: Boolean) {
    TextField(
        value = query,
        onValueChange = onQueryChange,
        enabled = enabled,
        singleLine = true,
        placeholder = { Text(stringResource(R.string.friends_search)) },
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0f),
            unfocusedIndicatorColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0f),
            disabledIndicatorColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0f),
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    )
}

@Composable
private fun SelectedChips(
    friends: List<Friend>,
    group: GroupSummary?,
    onRemove: (String) -> Unit,
    onRemoveGroup: (String) -> Unit,
) {
    AnimatedVisibility(
        visible = friends.isNotEmpty() || group != null,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 12.dp),
        ) {
            if (group != null) {
                item(key = "group-${group.id}") {
                    InputChip(
                        selected = true,
                        onClick = { onRemoveGroup(group.id) },
                        label = { Text(group.name) },
                        avatar = { GroupAvatar(group.name, group.memberAvatars, size = InputChipDefaults.AvatarSize) },
                        trailingIcon = {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.send_remove, group.name),
                                modifier = Modifier.size(InputChipDefaults.IconSize),
                            )
                        },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
            items(friends, key = { it.id }) { friend ->
                val removeLabel = stringResource(R.string.send_remove, friend.name)
                InputChip(
                    selected = true,
                    onClick = { onRemove(friend.id) },
                    label = { Text(friend.name) },
                    avatar = {
                        Avatar(
                            name = friend.name,
                            id = friend.id,
                            imageUrl = friend.imageUrl,
                            size = InputChipDefaults.AvatarSize,
                            shape = CircleShape,
                        )
                    },
                    trailingIcon = {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = removeLabel,
                            modifier = Modifier.size(InputChipDefaults.IconSize),
                        )
                    },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }
}

@Composable
private fun FriendList(
    friends: List<Friend>,
    groups: List<GroupSummary>,
    selectedIds: List<String>,
    selectedGroupId: String?,
    onToggle: (String) -> Unit,
    onToggleGroup: (String) -> Unit,
) {
    val groupsTitle = stringResource(R.string.friends_section_groups)
    val friendsTitle = stringResource(R.string.friends_section_friends)
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (groups.isNotEmpty()) {
            sectionHeader("groups", groupsTitle)
            itemsIndexed(groups, key = { _, group -> "group-${group.id}" }) { index, group ->
                val checked = group.id == selectedGroupId
                SegmentedListItem(
                    checked = checked,
                    onCheckedChange = { onToggleGroup(group.id) },
                    shapes = ListItemDefaults.segmentedShapes(index = index, count = groups.size),
                    leadingContent = { GroupAvatar(group.name, group.memberAvatars) },
                    supportingContent = {
                        Text(pluralStringResource(R.plurals.group_members, group.memberCount.toInt(), group.memberCount.toInt()))
                    },
                    trailingContent = { SelectionMark(checked) },
                    modifier = Modifier.animateItem(),
                ) {
                    Text(group.name, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
        if (friends.isNotEmpty()) {
            if (groups.isNotEmpty()) sectionHeader("friends", friendsTitle)
            itemsIndexed(friends, key = { _, friend -> friend.id }) { index, friend ->
                val checked = friend.id in selectedIds
                // Friends on app versions without encryption cannot get whisps yet.
                val needsUpdate = !friend.encryptionReady
                SegmentedListItem(
                    checked = checked,
                    onCheckedChange = { onToggle(friend.id) },
                    enabled = !needsUpdate || checked,
                    shapes = ListItemDefaults.segmentedShapes(index = index, count = friends.size),
                    leadingContent = {
                        Avatar(
                            name = friend.name,
                            id = friend.id,
                            imageUrl = friend.imageUrl,
                            modifier = if (needsUpdate) Modifier.alpha(0.5f) else Modifier,
                        )
                    },
                    supportingContent = when {
                        needsUpdate -> {
                            { Text(stringResource(R.string.send_needs_update)) }
                        }
                        friend.streak > 0u -> {
                            { Streak(friend.streak) }
                        }
                        else -> null
                    },
                    trailingContent = if (needsUpdate && !checked) null else {
                        { SelectionMark(checked) }
                    },
                    modifier = Modifier.animateItem(),
                ) {
                    Text(friend.name, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
private fun Streak(days: UInt) {
    val description = pluralStringResource(R.plurals.send_streak, days.toInt(), days.toInt())
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.semantics(mergeDescendants = true) {},
    ) {
        Icon(
            Icons.Rounded.LocalFireDepartment,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(description, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SelectionMark(checked: Boolean) {
    val scale by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "check",
    )
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SendBar(picker: RecipientPicker, onSend: () -> Unit) {
    val count = picker.selectedIds.size
    val group = picker.selectedGroup
    val height = ButtonDefaults.MediumContainerHeight
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            val failure = when (val send = picker.send) {
                is SendStatus.Failed -> send.error.message()
                is SendStatus.Refused -> stringResource(
                    when (send.reason) {
                        SendRefusal.Suspended -> R.string.send_refused_suspended
                        SendRefusal.Unverified -> R.string.send_refused_unverified
                    },
                )
                else -> null
            }
            AnimatedVisibility(visible = failure != null) {
                Text(
                    text = failure.orEmpty(),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .padding(bottom = 12.dp, start = 8.dp, end = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Button(
                onClick = onSend,
                enabled = picker.hasRecipients && !picker.busy,
                shapes = ButtonDefaults.shapesFor(height),
                contentPadding = ButtonDefaults.contentPaddingFor(height),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(height),
            ) {
                AnimatedContent(
                    targetState = picker.busy,
                    transitionSpec = { (fadeIn() + scaleIn(initialScale = 0.8f)) togetherWith (fadeOut() + scaleOut()) },
                    label = "send-button",
                ) { enqueueing ->
                    if (enqueueing) {
                        LoadingIndicator(
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(40.dp),
                        )
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.AutoMirrored.Rounded.Send,
                                contentDescription = null,
                                modifier = Modifier.size(ButtonDefaults.iconSizeFor(height)),
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = when {
                                    group != null -> stringResource(R.string.send_button_group, group.name)
                                    count == 0 -> stringResource(R.string.send_button_empty)
                                    else -> pluralStringResource(R.plurals.send_button, count, count)
                                },
                                style = ButtonDefaults.textStyleFor(height),
                            )
                        }
                    }
                }
            }
        }
    }
}

internal val PreviewFriends = listOf(
    Friend("u1", "Avery", null, 12u),
    Friend("u2", "Jordan", null, 3u),
    Friend("u3", "Sam", null, 0u),
    Friend("u4", "Riley", null, 41u),
    Friend("u5", "Morgan", null, 0u),
)

/** Expo "Accept terms to send": shown once, before the first send under a new policy. */
@Composable
fun TermsDialog(terms: SendStatus.TermsRequired, onAccept: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = { if (!terms.saving) onDismiss() },
        icon = { Icon(Icons.Rounded.Gavel, contentDescription = null) },
        title = { Text(stringResource(R.string.terms_send_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.terms_send_body))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { context.openUrl(TERMS_URL) }) { Text(stringResource(R.string.terms_link)) }
                    TextButton(onClick = { context.openUrl(PRIVACY_URL) }) { Text(stringResource(R.string.privacy_link)) }
                }
                terms.error?.let { error ->
                    Text(
                        error.message(),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onAccept, enabled = !terms.saving) {
                Text(stringResource(if (terms.saving) R.string.terms_saving else R.string.terms_accept_send))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !terms.saving) { Text(stringResource(R.string.action_not_now)) }
        },
    )
}

const val TERMS_URL = "https://whisp.chat/terms"
const val PRIVACY_URL = "https://whisp.chat/privacy"

fun android.content.Context.openUrl(url: String) {
    try {
        startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, url.toUri()))
    } catch (_: android.content.ActivityNotFoundException) {
        // No browser: nothing sensible to open; the link text stays visible.
    }
}
