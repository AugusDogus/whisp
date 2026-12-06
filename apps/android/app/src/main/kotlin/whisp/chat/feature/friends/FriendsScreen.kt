package whisp.chat.feature.friends

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Square
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButtonMenu
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.material3.ToggleFloatingActionButtonDefaults.animateIcon
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.material3.animateFloatingActionButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import whisp.chat.R
import whisp.chat.core.Account
import whisp.chat.core.FailureReason
import whisp.chat.core.Friend
import whisp.chat.core.FriendActivity
import whisp.chat.core.GroupSummary
import whisp.chat.core.MediaKind
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxStatus
import whisp.chat.core.PendingSendState
import whisp.chat.data.FailureCopy
import whisp.chat.data.UiError
import whisp.chat.data.message
import whisp.chat.migration.MigrationNotice
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.components.MigrationNoticeCard
import whisp.chat.ui.components.ErrorPane
import whisp.chat.ui.components.GroupAvatar
import whisp.chat.ui.components.StatusPane
import whisp.chat.ui.components.StreakBadge
import whisp.chat.ui.components.icon
import whisp.chat.ui.components.relativeToNow
import whisp.chat.ui.components.sectionHeader
import java.time.Instant

/** Everything the friends list can ask for. Defaults keep previews and screenshots terse. */
data class FriendsActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onQueryChange: (String) -> Unit = {},
    val onOpenWhisps: (Friend) -> Unit = {},
    val onSendTo: (Friend) -> Unit = {},
    val onFriendMenu: (Friend) -> Unit = {},
    val onOpenGroup: (GroupSummary) -> Unit = {},
    val onGroupMenu: (GroupSummary) -> Unit = {},
    val onAddFriends: () -> Unit = {},
    val onNewGroup: () -> Unit = {},
    val onProfile: () -> Unit = {},
    val onRetrySend: (String) -> Unit = {},
    /** Retries the friend's paused direct sends. */
    val onRetryFriend: (Friend) -> Unit = {},
    val onDismissSend: (String) -> Unit = {},
    val onDismissNotice: (MigrationNotice) -> Unit = {},
)

@Composable
fun FriendsScreen(
    state: FriendsUiState,
    account: Account,
    snackbarHostState: SnackbarHostState,
    actions: FriendsActions,
    now: Instant = Instant.now(),
    /** What the Expo import has to say to this account ([MigrationNotice.signedIn]). */
    notices: List<MigrationNotice> = emptyList(),
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    var fabMenuOpen by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.friends_title)) },
                subtitle = if (state.unreadCount > 0) {
                    { Text(pluralStringResource(R.plurals.inbox_new_count, state.unreadCount, state.unreadCount)) }
                } else {
                    null
                },
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.inbox_back_to_camera))
                    }
                },
                actions = {
                    RequestsButton(count = state.requestCount, onClick = actions.onAddFriends)
                    IconButton(onClick = actions.onProfile) {
                        Avatar(
                            name = account.name,
                            id = account.id,
                            imageUrl = account.imageUrl,
                            size = 32.dp,
                            shape = CircleShape,
                            modifier = Modifier.semantics { contentDescription = account.name },
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
        floatingActionButton = {
            FriendsFabMenu(
                expanded = fabMenuOpen,
                onExpandedChange = { fabMenuOpen = it },
                actions = actions,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        val pullState = rememberPullToRefreshState()
        PullToRefreshBox(
            isRefreshing = state.refreshing && !state.loading,
            onRefresh = actions.onRefresh,
            state = pullState,
            modifier = Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding()),
            indicator = {
                PullToRefreshDefaults.LoadingIndicator(
                    state = pullState,
                    isRefreshing = state.refreshing && !state.loading,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            },
        ) {
            val nothing = state.friends.isEmpty() && state.groups.isEmpty() && state.needsAttention.isEmpty()
            when {
                nothing && state.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    LoadingIndicator(Modifier.size(72.dp))
                }
                nothing && state.error != null -> ErrorPane(
                    title = stringResource(R.string.friends_failed),
                    error = state.error,
                    onRetry = actions.onRefresh,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 48.dp),
                )
                nothing -> StatusPane(
                    icon = Icons.Rounded.PersonAdd,
                    title = stringResource(R.string.friends_empty_title),
                    body = stringResource(R.string.friends_empty_body),
                    actionLabel = stringResource(R.string.friends_add),
                    onAction = actions.onAddFriends,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 48.dp),
                )
                else -> FriendsList(state, actions, notices, now, bottomPadding = padding.calculateBottomPadding())
            }
        }
    }
}

@Composable
private fun RequestsButton(count: Int, onClick: () -> Unit) {
    val label = if (count > 0) {
        pluralStringResource(R.plurals.friends_requests_pending, count, count)
    } else {
        stringResource(R.string.friends_add)
    }
    IconButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = label }) {
        BadgedBox(badge = { if (count > 0) Badge { Text(count.toString()) } }) {
            Icon(Icons.Rounded.PersonAdd, contentDescription = null)
        }
    }
}

@Composable
private fun FriendsFabMenu(expanded: Boolean, onExpandedChange: (Boolean) -> Unit, actions: FriendsActions) {
    val menuLabel = stringResource(R.string.friends_menu)
    FloatingActionButtonMenu(
        expanded = expanded,
        button = {
            ToggleFloatingActionButton(
                checked = expanded,
                onCheckedChange = onExpandedChange,
                modifier = Modifier
                    .semantics {
                        traversalIndex = -1f
                        contentDescription = menuLabel
                    }
                    .animateFloatingActionButton(visible = true, alignment = Alignment.BottomEnd),
            ) {
                val icon = if (checkedProgress > 0.5f) Icons.Rounded.Close else Icons.Rounded.Add
                Icon(icon, contentDescription = null, modifier = Modifier.animateIcon({ checkedProgress }))
            }
        },
    ) {
        FloatingActionButtonMenuItem(
            onClick = {
                onExpandedChange(false)
                actions.onAddFriends()
            },
            icon = { Icon(Icons.Rounded.PersonAdd, contentDescription = null) },
            text = { Text(stringResource(R.string.friends_add)) },
        )
        FloatingActionButtonMenuItem(
            onClick = {
                onExpandedChange(false)
                actions.onNewGroup()
            },
            icon = { Icon(Icons.Rounded.GroupAdd, contentDescription = null) },
            text = { Text(stringResource(R.string.groups_new)) },
        )
        FloatingActionButtonMenuItem(
            onClick = {
                onExpandedChange(false)
                actions.onBack()
            },
            icon = { Icon(Icons.Rounded.PhotoCamera, contentDescription = null) },
            text = { Text(stringResource(R.string.friends_take_whisp)) },
        )
    }
}

@Composable
private fun FriendsList(
    state: FriendsUiState,
    actions: FriendsActions,
    notices: List<MigrationNotice>,
    now: Instant,
    bottomPadding: Dp,
) {
    val attentionTitle = stringResource(R.string.friends_section_attention)
    val groupsTitle = stringResource(R.string.friends_section_groups)
    val friendsTitle = stringResource(R.string.friends_section_friends)
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = bottomPadding + 120.dp),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "search", contentType = "search") {
            SearchField(query = state.query, onQueryChange = actions.onQueryChange)
        }
        if (state.error != null) {
            item(key = "error", contentType = "error") { RefreshProblem(state.error) }
        }
        items(notices, key = { "notice-$it" }, contentType = { "notice" }) { notice ->
            MigrationNoticeCard(
                notice,
                Modifier
                    .padding(top = 8.dp)
                    .animateItem(),
                onDismiss = { actions.onDismissNotice(notice) },
            )
        }
        val attention = state.needsAttention
        if (attention.isNotEmpty()) {
            sectionHeader("attention", attentionTitle)
            itemsIndexed(attention, key = { _, item -> "out-${item.jobId}" }) { index, item ->
                AttentionRow(
                    item = item,
                    recipients = recipientsLabel(item, state),
                    names = if (item.groupId == null) FailureCopy.knownNames(item.recipientIds, state::nameOf) else emptyList(),
                    index = index,
                    count = attention.size,
                    onRetry = { actions.onRetrySend(item.jobId) },
                    onDismiss = { actions.onDismissSend(item.jobId) },
                    modifier = Modifier.animateItem(),
                )
            }
        }
        val groups = state.visibleGroups
        if (groups.isNotEmpty()) {
            sectionHeader("groups", groupsTitle)
            itemsIndexed(groups, key = { _, group -> "group-${group.id}" }) { index, group ->
                GroupRow(
                    group = group,
                    index = index,
                    count = groups.size,
                    now = now,
                    onClick = { actions.onOpenGroup(group) },
                    onLongClick = { actions.onGroupMenu(group) },
                    modifier = Modifier.animateItem(),
                )
            }
        }
        val friends = state.visibleFriends
        if (friends.isNotEmpty()) {
            sectionHeader("friends", friendsTitle)
            itemsIndexed(friends, key = { _, friend -> "friend-${friend.id}" }) { index, friend ->
                FriendRow(
                    friend = friend,
                    index = index,
                    count = friends.size,
                    now = now,
                    onClick = { if (friend.unreadCount > 0u) actions.onOpenWhisps(friend) else actions.onSendTo(friend) },
                    onLongClick = { actions.onFriendMenu(friend) },
                    onRetry = { actions.onRetryFriend(friend) },
                    modifier = Modifier.animateItem(),
                )
            }
        } else if (state.query.isNotBlank()) {
            item(key = "no-matches") {
                Text(
                    text = stringResource(R.string.send_no_matches, state.query.trim()),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp),
                )
            }
        }
    }
}

@Composable
private fun recipientsLabel(item: OutboxItem, state: FriendsUiState): String {
    val group = item.groupId?.let { id -> state.groups.firstOrNull { it.id == id } }
    if (group != null) return group.name
    val names = item.recipientIds.map { state.nameOf(it) ?: stringResource(R.string.inbox_unknown_sender) }
    return when {
        names.size <= 2 -> names.joinToString(", ")
        else -> pluralStringResource(R.plurals.outbox_and_more, names.size - 2, names.take(2).joinToString(", "), names.size - 2)
    }
}

@Composable
fun SearchField(query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier, placeholder: String? = null) {
    val transparent = Color.Transparent
    TextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        placeholder = { Text(placeholder ?: stringResource(R.string.friends_search)) },
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.action_clear))
                }
            }
        } else {
            null
        },
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = transparent,
            unfocusedIndicatorColor = transparent,
            disabledIndicatorColor = transparent,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp),
    )
}

@Composable
private fun RefreshProblem(error: UiError) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(error.icon(), contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Text(error.message(), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun FriendRow(
    friend: Friend,
    index: Int,
    count: Int,
    now: Instant,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val unread = friend.unreadCount.toInt()
    SegmentedListItem(
        onClick = onClick,
        onLongClick = onLongClick,
        onLongClickLabel = stringResource(R.string.friends_more_actions),
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface),
        leadingContent = {
            UnreadRing(unread > 0) {
                Avatar(name = friend.name, id = friend.id, imageUrl = friend.imageUrl, size = 44.dp, shape = CircleShape)
            }
        },
        supportingContent = {
            ActivityLine(friend.activity, now, onRetry = onRetry, retryLabel = stringResource(R.string.friends_retry_send, friend.name))
        },
        trailingContent = if (unread > 0) {
            { UnreadCount(unread) }
        } else {
            null
        },
        modifier = modifier,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                friend.name,
                style = if (unread > 0) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (friend.streak > 0u) StreakBadge(friend.streak, friend.streakHoursLeft(now).takeIf { friend.streakAtRisk(now) })
        }
    }
}

/** An ember ring around the avatar while there are unopened whisps. */
@Composable
private fun UnreadRing(active: Boolean, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .size(52.dp)
            .then(
                if (active) Modifier.border(2.5.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier,
            ),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun UnreadCount(count: Int) {
    Box(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = if (count > 99) "99+" else count.toString(),
            color = MaterialTheme.colorScheme.onPrimary,
            style = MaterialTheme.typography.labelLargeEmphasized,
        )
    }
}

@Composable
fun mediaKindColor(kind: MediaKind?): Color = when (kind) {
    MediaKind.VIDEO -> MaterialTheme.colorScheme.tertiary
    MediaKind.PHOTO, null -> MaterialTheme.colorScheme.primary
}

/**
 * Expo's status line: what last happened between you and this friend. A paused
 * send is its own button (Expo's "Send paused · Tap to retry"), calling [onRetry].
 */
@Composable
fun ActivityLine(activity: FriendActivity?, now: Instant, onRetry: () -> Unit = {}, retryLabel: String? = null) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    when (activity) {
        is FriendActivity.Sending -> StatusRow(
            modifier = if (activity.state == PendingSendState.BLOCKED) {
                Modifier
                    .heightIn(min = 48.dp)
                    .clickable(onClickLabel = retryLabel, role = Role.Button, onClick = onRetry)
            } else {
                Modifier
            },
            leading = {
                when (activity.state) {
                    PendingSendState.BLOCKED -> Icon(Icons.Rounded.PauseCircleOutline, null, tint = muted, modifier = Modifier.size(16.dp))
                    PendingSendState.UPLOADING, PendingSendState.RETRYING -> LoadingIndicator(Modifier.size(18.dp))
                }
            },
            text = stringResource(
                when (activity.state) {
                    PendingSendState.UPLOADING -> R.string.activity_sending
                    PendingSendState.RETRYING -> R.string.outbox_retrying
                    PendingSendState.BLOCKED -> R.string.activity_paused_retry
                },
            ),
            color = muted,
        )
        is FriendActivity.SendFailed -> StatusRow(
            leading = { Icon(Icons.Rounded.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp)) },
            text = stringResource(
                if (activity.failure == FailureReason.RECIPIENT_UPDATE_REQUIRED) R.string.activity_failed_needs_update else R.string.activity_failed,
            ),
            color = MaterialTheme.colorScheme.error,
            bold = true,
        )
        is FriendActivity.Sent -> StatusRow(
            leading = {
                Icon(
                    if (activity.opened) Icons.AutoMirrored.Outlined.Send else Icons.AutoMirrored.Rounded.Send,
                    null,
                    tint = if (activity.opened) muted else mediaKindColor(activity.mediaKind),
                    modifier = Modifier.size(14.dp),
                )
            },
            text = stringResource(if (activity.opened) R.string.activity_opened else R.string.activity_sent),
            time = activity.at.relativeToNow(now),
            color = muted,
        )
        is FriendActivity.Received -> StatusRow(
            leading = {
                Icon(
                    if (activity.unread) Icons.Rounded.Square else Icons.Rounded.CropSquare,
                    null,
                    tint = if (activity.unread) mediaKindColor(activity.mediaKind) else muted,
                    modifier = Modifier.size(14.dp),
                )
            },
            text = stringResource(
                when {
                    !activity.unread -> R.string.activity_received
                    activity.mediaKind == MediaKind.VIDEO -> R.string.activity_new_video
                    else -> R.string.activity_new_whisp
                },
            ),
            time = activity.at.relativeToNow(now),
            color = if (activity.unread) mediaKindColor(activity.mediaKind) else muted,
            bold = activity.unread,
        )
        null -> Text(stringResource(R.string.activity_none), color = muted, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun StatusRow(
    leading: @Composable () -> Unit,
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    time: String? = null,
    bold: Boolean = false,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = modifier) {
        leading()
        Text(
            text = if (time != null) "$text · $time" else text,
            color = color,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (bold) FontWeight.SemiBold else null,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun GroupRow(
    group: GroupSummary,
    index: Int,
    count: Int,
    now: Instant,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val unread = group.unreadCount.toInt()
    val members = pluralStringResource(R.plurals.group_members, group.memberCount.toInt(), group.memberCount.toInt())
    val last = group.lastMessageAt?.let { at ->
        stringResource(if (group.lastSentByMe) R.string.group_last_sent else R.string.group_last_received, at.relativeToNow(now))
    }
    SegmentedListItem(
        onClick = onClick,
        onLongClick = onLongClick,
        onLongClickLabel = stringResource(R.string.friends_more_actions),
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface),
        leadingContent = {
            UnreadRing(unread > 0) { GroupAvatar(group.name, group.memberAvatars, size = 44.dp) }
        },
        supportingContent = {
            Text(
                listOfNotNull(members, last).joinToString(" · "),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingContent = if (unread > 0) {
            { UnreadCount(unread) }
        } else {
            null
        },
        modifier = modifier,
    ) {
        Text(
            group.name,
            style = if (unread > 0) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AttentionRow(
    item: OutboxItem,
    recipients: String,
    /** Every recipient's name, for "needs update" copy; empty when any is unknown. */
    names: List<String>,
    index: Int,
    count: Int,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val status = item.status
    val canRetry = status is OutboxStatus.Blocked
    SegmentedListItem(
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface),
        leadingContent = {
            ShapeMark(
                icon = if (canRetry) Icons.Rounded.PauseCircleOutline else Icons.Rounded.ErrorOutline,
                container = MaterialTheme.colorScheme.errorContainer,
                content = MaterialTheme.colorScheme.onErrorContainer,
            )
        },
        supportingContent = {
            val failure = when (status) {
                is OutboxStatus.Blocked -> status.failure
                is OutboxStatus.Failed -> status.failure
                else -> null
            }
            val resources = LocalResources.current
            Text(
                failure?.let { FailureCopy.send(resources, it, paused = canRetry, names = names) }
                    ?: stringResource(if (canRetry) R.string.outbox_blocked else R.string.outbox_failed),
            )
        },
        trailingContent = {
            ButtonGroup(
                overflowIndicator = {},
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                if (canRetry) {
                    customItem(
                        buttonGroupContent = {
                            FilledTonalButton(
                                onClick = onRetry,
                                shapes = ButtonDefaults.shapes(
                                    shape = ButtonGroupDefaults.connectedLeadingButtonShape,
                                    pressedShape = ButtonGroupDefaults.connectedLeadingButtonPressShape,
                                ),
                            ) { Text(stringResource(R.string.outbox_retry)) }
                        },
                        menuContent = {},
                    )
                }
                customItem(
                    buttonGroupContent = {
                        OutlinedButton(
                            onClick = onDismiss,
                            shapes = if (canRetry) {
                                ButtonDefaults.shapes(
                                    shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                                    pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape,
                                )
                            } else {
                                ButtonDefaults.shapes()
                            },
                        ) { Text(stringResource(R.string.outbox_dismiss)) }
                    },
                    menuContent = {},
                )
            }
        },
        modifier = modifier,
    ) {
        Text(stringResource(R.string.outbox_to, recipients), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ShapeMark(icon: ImageVector, container: Color, content: Color) {
    Box(
        Modifier
            .size(44.dp)
            .background(container, MaterialShapes.Sunny.toShape()),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(22.dp))
    }
}
