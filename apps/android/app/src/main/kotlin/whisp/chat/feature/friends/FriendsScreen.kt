package whisp.chat.feature.friends

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import whisp.chat.R
import whisp.chat.core.Account
import whisp.chat.core.Friend
import whisp.chat.core.GroupSummary
import whisp.chat.migration.MigrationNotice
import whisp.chat.ui.components.ErrorPane
import whisp.chat.ui.components.EmberBadge
import whisp.chat.ui.components.MigrationNoticeCard
import whisp.chat.ui.components.StatusPane
import whisp.chat.ui.components.hearthGlow
import whisp.chat.ui.components.icon
import whisp.chat.data.message
import whisp.chat.ui.components.sectionHeader
import whisp.chat.ui.theme.WhispTheme
import java.time.Instant

/** Friends lists shorter than this get the "better with friends" footer card. */
private const val FEW_FRIENDS = 8

/** Everything the friends list can ask for. Defaults keep previews and screenshots terse. */
data class FriendsActions(
    val onRefresh: () -> Unit = {},
    val onQueryChange: (String) -> Unit = {},
    /** Opens [Friend]'s unread whisps; the second argument is the avatar they fly out of. */
    val onOpenWhisps: (Friend, String) -> Unit = { _, _ -> },
    /** A stranger's whisps from the New rail: sender id, name, source avatar. */
    val onOpenStranger: (String, String?, String) -> Unit = { _, _, _ -> },
    val onSendTo: (Friend) -> Unit = {},
    val onFriendMenu: (Friend) -> Unit = {},
    val onOpenGroup: (GroupSummary) -> Unit = {},
    val onGroupMenu: (GroupSummary) -> Unit = {},
    val onAddFriends: () -> Unit = {},
    val onNewGroup: () -> Unit = {},
    val onRetrySend: (String) -> Unit = {},
    /** Retries the friend's paused direct sends. */
    val onRetryFriend: (Friend) -> Unit = {},
    val onDismissSend: (String) -> Unit = {},
    val onDismissNotice: (MigrationNotice) -> Unit = {},
)

@Composable
fun FriendsScreen(
    state: FriendsUiState,
    @Suppress("UNUSED_PARAMETER") account: Account,
    snackbarHostState: SnackbarHostState,
    actions: FriendsActions,
    now: Instant = Instant.now(),
    /** What the Expo import has to say to this account ([MigrationNotice.signedIn]). */
    notices: List<MigrationNotice> = emptyList(),
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    val unread = state.totalUnread
    Scaffold(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .hearthGlow(unread),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.friends_title)) },
                subtitle = if (unread > 0) {
                    {
                        Text(
                            pluralStringResource(R.plurals.inbox_new_count, unread, unread),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                } else {
                    null
                },
                actions = {
                    IconButton(onClick = actions.onNewGroup) {
                        Icon(Icons.Rounded.GroupAdd, contentDescription = stringResource(R.string.groups_new))
                    }
                    RequestsButton(count = state.requestCount, onClick = actions.onAddFriends)
                },
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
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
            val nothing = state.friends.isEmpty() && state.groups.isEmpty() && state.needsAttention.isEmpty() &&
                state.newRail.isEmpty()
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
                nothing -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
                    StatusPane(
                        icon = Icons.Rounded.PersonAdd,
                        title = stringResource(R.string.friends_empty_title),
                        body = stringResource(R.string.friends_empty_body),
                        actionLabel = stringResource(R.string.friends_add),
                        onAction = actions.onAddFriends,
                        heroShape = MaterialShapes.Clover4Leaf,
                        modifier = Modifier.padding(bottom = 48.dp),
                    )
                }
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
        BadgedBox(
            badge = {
                if (count > 0) EmberBadge(count)
            },
        ) {
            Icon(Icons.Rounded.PersonAdd, contentDescription = null)
        }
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
    val newTitle = stringResource(R.string.friends_section_new)
    val attentionTitle = stringResource(R.string.friends_section_attention)
    val groupsTitle = stringResource(R.string.friends_section_groups)
    val friendsTitle = stringResource(R.string.friends_section_friends)
    // At accessibility sizes the rail becomes full-width rows (spec 9.3).
    val largeText = LocalDensity.current.fontScale >= 1.5f
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = bottomPadding + 24.dp),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        modifier = Modifier
            .wrapReadableWidth()
            .fillMaxSize(),
    ) {
        item(key = "search", contentType = "search") {
            SearchField(query = state.query, onQueryChange = actions.onQueryChange)
        }
        if (state.error != null) {
            item(key = "error", contentType = "error") { RefreshProblem(state.error) }
        }
        if (state.requestCount > 0 && state.query.isBlank()) {
            item(key = "requests", contentType = "requests") {
                RequestsRow(state.requestCount, actions.onAddFriends, Modifier.animateItem())
            }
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
        val rail = state.newRail
        if (rail.isNotEmpty()) {
            sectionHeader("new", newTitle)
            if (largeText) {
                itemsIndexed(rail, key = { _, item -> "row-${item.key}" }) { index, item ->
                    NewRow(item, index, rail.size, actions, Modifier.animateItem())
                }
            } else {
                item(key = "rail", contentType = "rail") {
                    NewRail(rail, actions, Modifier.animateItem())
                }
            }
        }
        val attention = state.needsAttention
        if (attention.isNotEmpty()) {
            sectionHeader("attention", attentionTitle)
            items(attention, key = { "out-${it.jobId}" }) { item ->
                AttentionCard(
                    item = item,
                    recipients = recipientsLabel(item, state),
                    names = if (item.groupId == null) whisp.chat.data.FailureCopy.knownNames(item.recipientIds, state::nameOf) else emptyList(),
                    onRetry = { actions.onRetrySend(item.jobId) },
                    onDismiss = { actions.onDismissSend(item.jobId) },
                    modifier = Modifier
                        .padding(bottom = 6.dp)
                        .animateItem(),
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
                    actions = actions,
                    modifier = Modifier.animateItem(),
                )
            }
        } else if (state.query.isNotBlank() && groups.isEmpty()) {
            item(key = "no-matches") {
                StatusPane(
                    icon = Icons.Rounded.Search,
                    title = stringResource(R.string.send_no_matches, state.query.trim()),
                    heroShape = MaterialShapes.Cookie6Sided,
                    heroSize = 96.dp,
                    heroContainer = MaterialTheme.colorScheme.secondaryContainer,
                    heroContent = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(top = 24.dp),
                )
            }
        }
        if (state.friends.size < FEW_FRIENDS && state.query.isBlank()) {
            item(key = "few-friends", contentType = "footer") {
                FewFriendsCard(actions.onAddFriends, Modifier.padding(top = 20.dp).animateItem())
            }
        }
    }
    }
}

/** Caps lists at a readable width on medium and expanded windows (spec 2.5). */
private fun Modifier.wrapReadableWidth(): Modifier = this.widthIn(max = 640.dp)

@Composable
private fun RequestsRow(count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    SegmentedListItem(
        onClick = onClick,
        shapes = ListItemDefaults.segmentedShapes(index = 0, count = 1),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface),
        leadingContent = {
            Box(
                Modifier
                    .size(48.dp)
                    .clip(MaterialShapes.Cookie4Sided.toShape())
                    .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.PersonAdd, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        },
        trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null) },
        modifier = modifier.padding(top = 8.dp),
    ) {
        Text(
            pluralStringResource(R.plurals.friends_requests_row, count, count),
            style = MaterialTheme.typography.titleMediumEmphasized,
        )
    }
}

/** Fills the empty half of a short list: who to add next (spec 5.3). */
@Composable
private fun FewFriendsCard(onAddFriends: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier
                    .size(72.dp)
                    .clip(MaterialShapes.Cookie9Sided.toShape())
                    .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(R.drawable.whisp_flame),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSecondaryContainer),
                    modifier = Modifier.height(52.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.friends_footer_title),
                style = MaterialTheme.typography.titleLargeEmphasized,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.friends_footer_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = onAddFriends,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(Icons.Rounded.PersonAdd, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.friends_add))
            }
        }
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
private fun RefreshProblem(error: whisp.chat.data.UiError) {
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
