package whisp.chat.feature.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Photo
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFloatingActionButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import whisp.chat.R
import whisp.chat.core.Friend
import whisp.chat.core.InboxItem
import whisp.chat.core.MediaKind
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxStatus
import whisp.chat.data.UiError
import whisp.chat.data.message
import whisp.chat.feature.send.PreviewFriends
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.components.ErrorPane
import whisp.chat.ui.components.StatusPane
import whisp.chat.ui.components.icon
import whisp.chat.ui.components.relativeToNow
import whisp.chat.ui.theme.WhispTheme
import java.time.Instant

data class InboxActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onOpen: (InboxItem) -> Unit = {},
    val onRetrySend: (String) -> Unit = {},
    val onDismissSend: (String) -> Unit = {},
)

@Composable
fun InboxRoute(viewModel: InboxViewModel, onBack: () -> Unit, onOpen: (InboxItem) -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    LaunchedEffect(viewModel) {
        viewModel.actionErrors.collect { snackbar.showSnackbar(it.message(resources)) }
    }
    InboxScreen(
        state = state,
        snackbarHostState = snackbar,
        actions = InboxActions(
            onBack = onBack,
            onRefresh = viewModel::refresh,
            onOpen = onOpen,
            onRetrySend = viewModel::retry,
            onDismissSend = viewModel::dismiss,
        ),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InboxScreen(
    state: InboxUiState,
    snackbarHostState: SnackbarHostState,
    actions: InboxActions,
    now: Instant = Instant.now(),
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.inbox_title)) },
                subtitle = when {
                    state.inbox.isNotEmpty() -> {
                        { Text(pluralStringResource(R.plurals.inbox_new_count, state.inbox.size, state.inbox.size)) }
                    }
                    state.error == null && !state.refreshing -> {
                        { Text(stringResource(R.string.inbox_empty_title)) }
                    }
                    else -> null
                },
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.inbox_back_to_camera),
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
            MediumFloatingActionButton(onClick = actions.onBack) {
                Icon(
                    Icons.Rounded.PhotoCamera,
                    contentDescription = stringResource(R.string.inbox_back_to_camera),
                    modifier = Modifier.size(28.dp),
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        val pullState = rememberPullToRefreshState()
        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = actions.onRefresh,
            state = pullState,
            modifier = Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding()),
            indicator = {
                PullToRefreshDefaults.LoadingIndicator(
                    state = pullState,
                    isRefreshing = state.refreshing,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            },
        ) {
            when {
                state.isEmpty && state.refreshing -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    LoadingIndicator(Modifier.size(72.dp))
                }
                state.isEmpty && state.error != null -> ErrorPane(
                    title = stringResource(R.string.inbox_failed),
                    error = state.error,
                    onRetry = actions.onRefresh,
                    modifier = Modifier.fillMaxSize().padding(top = 48.dp),
                )
                else -> InboxList(state = state, actions = actions, now = now, bottomPadding = padding.calculateBottomPadding())
            }
        }
    }
}

@Composable
private fun InboxList(state: InboxUiState, actions: InboxActions, now: Instant, bottomPadding: Dp) {
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottomPadding + 112.dp),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (state.error != null) {
            item(key = "error") { RefreshProblem(state.error) }
        }
        section(R.string.inbox_new)
        if (state.inbox.isEmpty()) {
            item(key = "caught-up") {
                StatusPane(
                    icon = Icons.Rounded.Check,
                    title = stringResource(R.string.inbox_empty_title),
                    body = stringResource(R.string.inbox_empty_body),
                    modifier = Modifier.animateItem(),
                )
            }
        } else {
            itemsIndexed(state.inbox, key = { _, item -> "in-${item.deliveryId}" }) { index, item ->
                InboxRow(
                    item = item,
                    senderName = item.senderName ?: state.friendName(item.senderId),
                    index = index,
                    count = state.inbox.size,
                    now = now,
                    onOpen = { actions.onOpen(item) },
                    modifier = Modifier.animateItem(),
                )
            }
        }
        if (state.outbox.isNotEmpty()) {
            section(R.string.inbox_sending)
            itemsIndexed(state.outbox, key = { _, item -> "out-${item.jobId}" }) { index, item ->
                OutboxRow(
                    item = item,
                    recipients = item.recipientIds.map { state.friendName(it) ?: "?" },
                    index = index,
                    count = state.outbox.size,
                    onRetry = { actions.onRetrySend(item.jobId) },
                    onDismiss = { actions.onDismissSend(item.jobId) },
                    modifier = Modifier.animateItem(),
                )
            }
        }
        if (state.friends.isNotEmpty()) {
            section(R.string.inbox_friends)
            itemsIndexed(state.friends, key = { _, friend -> "friend-${friend.id}" }) { index, friend ->
                FriendRow(friend, index, state.friends.size, Modifier.animateItem())
            }
        }
    }
}

private fun LazyListScope.section(title: Int) {
    item(key = "section-$title") {
        Text(
            text = stringResource(title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(start = 8.dp, top = 20.dp, bottom = 8.dp)
                .semantics { heading() }
                .animateItem(),
        )
    }
}

@Composable
private fun RefreshProblem(error: UiError) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(error.icon(), contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Text(error.message(), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun InboxRow(
    item: InboxItem,
    senderName: String?,
    index: Int,
    count: Int,
    now: Instant,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val name = senderName ?: stringResource(R.string.inbox_unknown_sender)
    val kind = when (item.mediaKind) {
        MediaKind.PHOTO -> stringResource(R.string.inbox_photo)
        MediaKind.VIDEO -> stringResource(R.string.inbox_video)
        null -> stringResource(R.string.inbox_whisp)
    }
    SegmentedListItem(
        onClick = onOpen,
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        leadingContent = { Avatar(name = name, id = item.senderId, imageUrl = null) },
        supportingContent = { Text("$kind · ${item.receivedAt.relativeToNow(now)}") },
        trailingContent = { UnopenedMark(item.mediaKind) },
        modifier = modifier,
    ) {
        Text(name, style = MaterialTheme.typography.titleMediumEmphasized)
    }
}

/** A filled, scalloped tile: the "unopened whisp" signal. */
@Composable
private fun UnopenedMark(kind: MediaKind?) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(MaterialShapes.Cookie4Sided.toShape())
            .background(MaterialTheme.colorScheme.primary),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = when (kind) {
                MediaKind.VIDEO -> Icons.Rounded.Videocam
                MediaKind.PHOTO -> Icons.Rounded.Photo
                null -> Icons.Rounded.Visibility
            },
            contentDescription = stringResource(R.string.inbox_tap_to_view),
            tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun OutboxRow(
    item: OutboxItem,
    recipients: List<String>,
    index: Int,
    count: Int,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val to = when {
        recipients.size <= 2 -> recipients.joinToString(", ")
        else -> stringResource(R.string.outbox_and_more, recipients.take(2).joinToString(", "), recipients.size - 2)
    }
    val status = item.status
    StaticSegmentedItem(
        index = index,
        count = count,
        leadingContent = { OutboxMark(status) },
        supportingContent = {
            Text(
                when (status) {
                    is OutboxStatus.Sending ->
                        stringResource(if (status.lastError == null) R.string.outbox_sending else R.string.outbox_retrying)
                    is OutboxStatus.Blocked -> stringResource(R.string.outbox_blocked)
                    OutboxStatus.Sent -> stringResource(R.string.outbox_sent)
                    is OutboxStatus.Failed -> stringResource(R.string.outbox_failed)
                },
            )
        },
        trailingContent = when (status) {
            is OutboxStatus.Sending -> null
            OutboxStatus.Sent -> {
                { OutlinedButton(onClick = onDismiss) { Text(stringResource(R.string.outbox_dismiss)) } }
            }
            is OutboxStatus.Blocked, is OutboxStatus.Failed -> {
                { RetryDismissGroup(canRetry = status is OutboxStatus.Blocked, onRetry = onRetry, onDismiss = onDismiss) }
            }
        },
        modifier = modifier,
        headline = { Text(stringResource(R.string.outbox_to, to), maxLines = 1) },
    )
}

@Composable
private fun RetryDismissGroup(canRetry: Boolean, onRetry: () -> Unit, onDismiss: () -> Unit) {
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
}

@Composable
private fun OutboxMark(status: OutboxStatus) {
    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        when (status) {
            is OutboxStatus.Sending -> LoadingIndicator(Modifier.size(44.dp))
            OutboxStatus.Sent -> ShapeIcon(
                Icons.Rounded.Check,
                MaterialTheme.colorScheme.primaryContainer,
                MaterialTheme.colorScheme.onPrimaryContainer,
            )
            is OutboxStatus.Blocked, is OutboxStatus.Failed -> ShapeIcon(
                Icons.Rounded.ErrorOutline,
                MaterialTheme.colorScheme.errorContainer,
                MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@Composable
private fun ShapeIcon(
    icon: ImageVector,
    container: Color,
    content: Color,
) {
    Box(
        Modifier
            .size(44.dp)
            .clip(MaterialShapes.Sunny.toShape())
            .background(container),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun FriendRow(friend: Friend, index: Int, count: Int, modifier: Modifier = Modifier) {
    StaticSegmentedItem(
        index = index,
        count = count,
        leadingContent = { Avatar(name = friend.name, id = friend.id, imageUrl = friend.imageUrl, size = 40.dp) },
        trailingContent = if (friend.streak > 0u) {
            {
                val streak = pluralStringResource(R.plurals.send_streak, friend.streak.toInt(), friend.streak.toInt())
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clearAndSetSemantics { contentDescription = streak },
                ) {
                    Icon(
                        Icons.Rounded.LocalFireDepartment,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(friend.streak.toString(), style = MaterialTheme.typography.labelLarge)
                }
            }
        } else {
            null
        },
        modifier = modifier,
        headline = { Text(friend.name) },
    )
}

/** A non-interactive row styled like its [SegmentedListItem] neighbours. */
@Composable
private fun StaticSegmentedItem(
    index: Int,
    count: Int,
    headline: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    leadingContent: @Composable (() -> Unit)? = null,
    supportingContent: @Composable (() -> Unit)? = null,
    trailingContent: @Composable (() -> Unit)? = null,
) {
    ListItem(
        headlineContent = headline,
        leadingContent = leadingContent,
        supportingContent = supportingContent,
        trailingContent = trailingContent,
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = modifier.clip(ListItemDefaults.segmentedShapes(index = index, count = count).shape),
    )
}

private val PreviewNow: Instant = Instant.parse("2026-12-05T12:00:00Z")

internal val PreviewInbox = InboxUiState(
    inbox = listOf(
        InboxItem("d1", "m1", "u1", "Avery", PreviewNow.minusSeconds(120), MediaKind.PHOTO),
        InboxItem("d2", "m2", "u4", "Riley", PreviewNow.minusSeconds(3_600), MediaKind.PHOTO),
        InboxItem("d3", "m3", "u2", null, PreviewNow.minusSeconds(86_400), null),
    ),
    outbox = listOf(
        OutboxItem("j1", MediaKind.PHOTO, listOf("u1", "u2"), PreviewNow, OutboxStatus.Sending(null)),
        OutboxItem("j2", MediaKind.PHOTO, listOf("u3"), PreviewNow, OutboxStatus.Failed("Expired")),
    ),
    friends = PreviewFriends,
    refreshing = false,
)

@Preview(name = "Inbox", heightDp = 1100)
@Composable
private fun InboxPreview() {
    WhispTheme(dynamicColor = false) {
        InboxScreen(PreviewInbox, remember { SnackbarHostState() }, InboxActions(), now = PreviewNow)
    }
}

@Preview(name = "Inbox, not available")
@Composable
private fun InboxUnavailablePreview() {
    WhispTheme(dynamicColor = false) {
        InboxScreen(
            InboxUiState(refreshing = false, error = UiError.NotAvailableYet),
            remember { SnackbarHostState() },
            InboxActions(),
        )
    }
}
