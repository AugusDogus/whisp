package whisp.chat.feature.friends

import androidx.compose.foundation.Image
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MenuDefaults
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import whisp.chat.ui.components.rememberWhispHaptics
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.add
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import whisp.chat.ui.components.EmberAvatarInset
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
import androidx.compose.material3.TopAppBarScrollBehavior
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
import androidx.compose.ui.graphics.luminance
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import whisp.chat.R
import whisp.chat.ui.components.Tooltipped
import whisp.chat.ui.components.SkeletonBar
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
import whisp.chat.data.title
import whisp.chat.ui.components.sectionHeader
import whisp.chat.ui.theme.WhispTheme
import java.time.Instant

/** Fewer friends than this get the "better with friends" footer card (both apps). */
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
    val onSendToGroup: (GroupSummary) -> Unit = {},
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
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState()).followingTheList()
    val unread = state.totalUnread
    BoxWithConstraints {
    // On wide windows the list is capped and centered; the title lines up with it.
    val sideInset = ((maxWidth - ReadableWidth) / 2).coerceAtLeast(0.dp)
    Scaffold(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .hearthGlow(unread),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.friends_title)) },
                subtitle = if (unread > 0) {
                    {
                        // In dark the rings and badges already carry the accent; the count reads neutral.
                        val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                        Text(
                            pluralStringResource(R.plurals.inbox_new_count, unread, unread),
                            color = if (dark) MaterialTheme.colorScheme.onSurfaceVariant else WhispTheme.signalInk,
                        )
                    }
                } else {
                    null
                },
                actions = {
                    AddMenu(requestCount = state.requestCount, onAddFriends = actions.onAddFriends, onNewGroup = actions.onNewGroup)
                },
                scrollBehavior = scrollBehavior,
                windowInsets = TopAppBarDefaults.windowInsets.add(WindowInsets(left = sideInset, right = sideInset)),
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
            isRefreshing = state.showsPullSpinner,
            onRefresh = actions.onRefresh,
            state = pullState,
            modifier = Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding()),
            indicator = {
                PullToRefreshDefaults.LoadingIndicator(
                    state = pullState,
                    isRefreshing = state.showsPullSpinner,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            },
        ) {
            // The bar hears the list before pull to refresh does: scrolling back to the
            // top opens the large title first, and only a pull past that refreshes.
            Box(Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection)) {
            val nothing = state.friends.isEmpty() && state.groups.isEmpty() && state.needsAttention.isEmpty() &&
                state.newRail.isEmpty()
            when {
                nothing && state.loading -> FriendsSkeleton()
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
    }
}

/**
 * The bar moves only with the list: it collapses as the list scrolls and opens
 * again only once the list is back at its top. Material's bar can also be dragged
 * open on its own, which, with the list scrolled, put the large title over the
 * list (a drag back down that started on the bar). Pinned in that one respect: the
 * pin turns off only that drag; the list's nested scroll still drives the bar.
 */
@Composable
private fun TopAppBarScrollBehavior.followingTheList(): TopAppBarScrollBehavior {
    val behavior = this
    return remember(behavior) {
        object : TopAppBarScrollBehavior by behavior {
            override val isPinned: Boolean get() = true
        }
    }
}

/**
 * The one add action (spec 4.1): a tonal "+" carrying the request badge, opening
 * an expressive menu that names both choices, so two look-alike person glyphs
 * never have to be told apart.
 */
@Composable
private fun AddMenu(requestCount: Int, onAddFriends: () -> Unit, onNewGroup: () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val label = if (requestCount > 0) {
        pluralStringResource(R.plurals.friends_add_menu_requests, requestCount, requestCount)
    } else {
        stringResource(R.string.friends_add_menu)
    }
    Box(Modifier.padding(end = 8.dp)) {
        Tooltipped(stringResource(R.string.friends_add_menu)) {
            BadgedBox(badge = { if (requestCount > 0) EmberBadge(requestCount) }) {
                FilledTonalIconButton(
                    // A menu opening needs no haptic (ContextClick is for a whisp arriving on camera).
                    onClick = { open = true },
                    shapes = IconButtonDefaults.shapes(),
                    modifier = Modifier.semantics { contentDescription = label },
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                }
            }
        }
        DropdownMenuPopup(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 0, count = 1)) {
                DropdownMenuItem(
                    onClick = {
                        open = false
                        onAddFriends()
                    },
                    text = { Text(stringResource(R.string.friends_add)) },
                    shape = MenuDefaults.leadingItemShape,
                    leadingIcon = { Icon(Icons.Rounded.PersonAdd, contentDescription = null) },
                    supportingText = if (requestCount > 0) {
                        {
                            Text(
                                pluralStringResource(R.plurals.friends_requests_row, requestCount, requestCount),
                                color = WhispTheme.signalInk,
                            )
                        }
                    } else {
                        { Text(stringResource(R.string.friends_add_menu_by_username)) }
                    },
                )
                DropdownMenuItem(
                    onClick = {
                        open = false
                        onNewGroup()
                    },
                    text = { Text(stringResource(R.string.groups_new)) },
                    shape = MenuDefaults.trailingItemShape,
                    leadingIcon = { Icon(Icons.Rounded.GroupAdd, contentDescription = null) },
                    supportingText = { Text(stringResource(R.string.friends_add_menu_group_body)) },
                )
            }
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
            item(key = "error", contentType = "error") { RefreshProblem(state.error, actions.onRefresh) }
        }
        // The rail first: it is what people come here for.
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
        // Searching shows only matches: stalled sends and requests wait until the query clears.
        val attention = if (state.query.isBlank()) state.needsAttention else emptyList()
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
                    onSend = { actions.onSendToGroup(group) },
                    modifier = Modifier.animateItem(),
                )
            }
        }
        val friends = state.visibleFriends
        if (friends.isNotEmpty()) {
            sectionHeader("friends", friendsTitle)
            itemsIndexed(friends, key = { _, friend -> "friend-${friend.id}" }) { index, friend ->
                FriendRow(
                    friend = friend.showingUnread(state.unreadFrom(friend.id).lastOrNull { it.groupId == null }),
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

/**
 * First load: the list's own shape in placeholders (search, three rail faces,
 * five rows) so nothing jumps when it arrives. A slow pulse, still under reduce
 * motion. The expressive LoadingIndicator stays with pull to refresh.
 */
@Composable
private fun FriendsSkeleton() {
    val label = stringResource(R.string.friends_loading)
    val pulse = if (WhispTheme.ambientMotion) {
        rememberInfiniteTransition(label = "skeleton").animateFloat(
            initialValue = 1f,
            targetValue = 0.55f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "pulse",
        )
    } else {
        null
    }
    val fill = MaterialTheme.colorScheme.surfaceContainerHighest
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .wrapReadableWidth()
                .fillMaxSize()
                .padding(start = 16.dp, end = 16.dp, top = 4.dp)
                .graphicsLayer { alpha = pulse?.value ?: 1f }
                .clearAndSetSemantics { contentDescription = label },
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp)
                    .height(56.dp)
                    .background(fill, CircleShape),
            )
            SkeletonBar(width = 40.dp, color = fill, modifier = Modifier.padding(start = 8.dp, top = 24.dp, bottom = 12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(horizontal = 4.dp)) {
                repeat(3) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .width(84.dp)
                            .padding(vertical = 6.dp),
                    ) {
                        Box(Modifier.size(64.dp + EmberAvatarInset * 2), contentAlignment = Alignment.Center) {
                            Box(Modifier.size(64.dp).background(fill, CircleShape))
                        }
                        SkeletonBar(width = 44.dp, color = fill, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
            SkeletonBar(width = 64.dp, color = fill, modifier = Modifier.padding(start = 8.dp, top = 24.dp, bottom = 12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                repeat(5) { index ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                MaterialTheme.colorScheme.surface,
                                ListItemDefaults.segmentedShapes(index = index, count = 5).shape,
                            )
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Box(Modifier.size(52.dp + EmberAvatarInset * 2), contentAlignment = Alignment.Center) {
                            Box(Modifier.size(52.dp).background(fill, CircleShape))
                        }
                        Spacer(Modifier.width(16.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            SkeletonBar(width = listOf(96.dp, 72.dp, 120.dp, 84.dp, 104.dp)[index], color = fill, height = 16.dp)
                            SkeletonBar(width = listOf(140.dp, 168.dp, 120.dp, 152.dp, 132.dp)[index], color = fill)
                        }
                    }
                }
            }
        }
    }
}

/** The list's cap on medium and expanded windows (spec 2.5). */
private val ReadableWidth = 640.dp

/** Caps lists at a readable width on medium and expanded windows (spec 2.5). */
private fun Modifier.wrapReadableWidth(): Modifier = this.widthIn(max = ReadableWidth)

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
            // The brand mark, as everywhere: a primary cookie with the flame knocked out.
            Box(
                Modifier
                    .size(72.dp)
                    .clip(MaterialShapes.Cookie9Sided.toShape())
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(R.drawable.whisp_flame),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onPrimary),
                    modifier = Modifier.height(44.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.friends_footer_title),
                style = MaterialTheme.typography.titleLarge,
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
fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    leading: @Composable () -> Unit = { Icon(Icons.Rounded.Search, contentDescription = null) },
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    val transparent = Color.Transparent
    TextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        placeholder = {
            // At accessibility sizes the long placeholder would wrap into a two-line pill.
            val short = LocalDensity.current.fontScale >= 1.5f
            Text(
                placeholder ?: stringResource(if (short) R.string.friends_search_short else R.string.friends_search),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingIcon = leading,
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
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = ImeAction.Search),
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp),
    )
}

@Composable
private fun RefreshProblem(error: whisp.chat.data.UiError, onRetry: () -> Unit) {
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
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(error.icon(), contentDescription = null)
                Spacer(Modifier.width(12.dp))
                Text(error.title(), style = MaterialTheme.typography.titleMediumEmphasized, modifier = Modifier.semantics { heading() })
            }
            Text(error.message(), style = MaterialTheme.typography.bodyMedium)
            if (error.retryable) {
                Button(onClick = onRetry, shapes = ButtonDefaults.shapes(), modifier = Modifier.align(Alignment.End)) {
                    Text(stringResource(R.string.action_try_again))
                }
            }
        }
    }
}
