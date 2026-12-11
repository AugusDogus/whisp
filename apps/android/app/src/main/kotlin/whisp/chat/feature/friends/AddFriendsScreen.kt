package whisp.chat.feature.friends

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.MaterialShapes
import androidx.compose.ui.text.input.KeyboardType
import whisp.chat.ui.components.rememberWhispHaptics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PersonSearch
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import whisp.chat.R
import whisp.chat.ui.theme.WhispTheme
import whisp.chat.ui.components.SkeletonRows
import androidx.compose.material3.toShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Share
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import android.content.Intent
import whisp.chat.core.FriendRequest
import whisp.chat.core.Relationship
import whisp.chat.core.UserSearchResult
import whisp.chat.data.message
import whisp.chat.feature.safety.SafetyMenuButton
import whisp.chat.feature.safety.SafetyMessage
import whisp.chat.feature.safety.SafetyPrompts
import whisp.chat.feature.safety.SafetyUser
import whisp.chat.feature.safety.UserSafetyViewModel
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.components.ErrorPane
import whisp.chat.ui.components.StatusPane
import whisp.chat.ui.components.sectionHeader

data class AddFriendsActions(
    val onBack: () -> Unit = {},
    val onQueryChange: (String) -> Unit = {},
    val onRetry: () -> Unit = {},
    val onAdd: (UserSearchResult) -> Unit = {},
    val onAccept: (FriendRequest) -> Unit = {},
    val onDecline: (FriendRequest) -> Unit = {},
    val onRefresh: () -> Unit = {},
    /** A result who is already a friend: compose to them. */
    val onSendTo: (UserSearchResult) -> Unit = {},
    /** Scan a friend's whisp code. */
    val onScan: () -> Unit = {},
    /** Report and block for a listed person (Expo `SafetyMenu`). */
    val safetyMenu: @Composable (SafetyUser) -> Unit = {},
)

@Composable
fun AddFriendsRoute(
    viewModel: AddFriendsViewModel,
    safety: UserSafetyViewModel,
    onBack: () -> Unit,
    /** Your own @username, to share; null when the account has none. */
    username: String? = null,
    onSendTo: (UserSearchResult) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    SafetyPrompts(safety) { message ->
        snackbar.showSnackbar(
            when (message) {
                is SafetyMessage.Blocked -> resources.getString(R.string.safety_blocked, message.name)
                SafetyMessage.Reported -> resources.getString(R.string.report_sent)
            },
        )
    }
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            snackbar.showSnackbar(
                when (message) {
                    is AddFriendsMessage.RequestSent -> resources.getString(R.string.add_friends_sent, message.name)
                    is AddFriendsMessage.Accepted -> resources.getString(R.string.add_friends_accepted, message.name)
                    is AddFriendsMessage.Failed -> message.error.message(resources)
                },
            )
        }
    }
    AddFriendsScreen(
        state = state,
        snackbarHostState = snackbar,
        username = username,
        actions = AddFriendsActions(
            onBack = onBack,
            onQueryChange = viewModel::setQuery,
            onRetry = viewModel::retrySearch,
            onAdd = viewModel::sendRequest,
            onAccept = viewModel::accept,
            onDecline = viewModel::decline,
            onRefresh = viewModel::refresh,
            onSendTo = onSendTo,
            onScan = {
                scanFriendCode(context) { scan ->
                    when (scan) {
                        is FriendCodeScan.Found -> viewModel.searchNow(scan.username)
                        FriendCodeScan.NotACode -> scope.launch { snackbar.showSnackbar(resources.getString(R.string.add_friends_not_a_code)) }
                        FriendCodeScan.Failed -> scope.launch { snackbar.showSnackbar(resources.getString(R.string.add_friends_scanner_failed)) }
                    }
                }
            },
            safetyMenu = { user -> SafetyMenuButton(user, safety) },
        ),
    )
}

@Composable
fun AddFriendsScreen(
    state: AddFriendsUiState,
    snackbarHostState: SnackbarHostState,
    actions: AddFriendsActions,
    username: String? = null,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    var showingCode by rememberSaveable { mutableStateOf(false) }
    if (showingCode && username != null) FriendCodeSheet(username) { showingCode = false }
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            MediumFlexibleTopAppBar(
                title = { Text(stringResource(R.string.add_friends_title)) },
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = {
                    IconButton(onClick = actions.onScan) {
                        Icon(Icons.Rounded.QrCodeScanner, contentDescription = stringResource(R.string.add_friends_scan))
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        val requestsTitle = stringResource(R.string.add_friends_requests)
        val resultsTitle = stringResource(R.string.add_friends_results)
        androidx.compose.material3.pulltorefresh.PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = actions.onRefresh,
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
        LazyColumn(
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding() + 4.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxSize(),
        ) {
            item(key = "search") {
                SearchField(
                    query = state.query,
                    onQueryChange = actions.onQueryChange,
                    placeholder = stringResource(R.string.add_friends_search),
                    leading = { Text("@", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                    keyboardType = KeyboardType.Ascii,
                )
            }
            item(key = "hint") {
                Text(
                    stringResource(R.string.add_friends_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 4.dp),
                )
            }
            when (val search = state.search) {
                UserSearch.Idle -> Unit
                is UserSearch.Searching -> item(key = "searching") {
                    val label = stringResource(R.string.add_friends_searching, search.query)
                    Column {
                        Text(
                            label,
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 8.dp, top = 20.dp, bottom = 8.dp),
                        )
                        SkeletonRows(label, count = 2, face = 48.dp)
                    }
                }
                is UserSearch.Yourself -> item(key = "yourself") {
                    StatusPane(
                        icon = Icons.Rounded.QrCode2,
                        title = stringResource(R.string.add_friends_yourself_title),
                        body = stringResource(R.string.add_friends_yourself_body),
                        actionLabel = username?.let { stringResource(R.string.add_friends_show_code) },
                        onAction = username?.let { { showingCode = true } },
                        heroShape = MaterialShapes.Cookie6Sided,
                        heroSize = 96.dp,
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                is UserSearch.Failed -> item(key = "search-failed") {
                    ErrorPane(stringResource(R.string.add_friends_search_failed), search.error, actions.onRetry)
                }
                is UserSearch.Results -> {
                    if (search.users.isEmpty()) {
                        item(key = "no-results") {
                            StatusPane(
                                icon = Icons.Rounded.SearchOff,
                                title = stringResource(R.string.add_friends_no_results, search.query),
                                body = stringResource(R.string.add_friends_no_results_body),
                                heroShape = MaterialShapes.Cookie6Sided,
                                heroSize = 96.dp,
                                modifier = Modifier
                                    .padding(top = 8.dp)
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    } else {
                        sectionHeader("results", resultsTitle)
                    }
                    itemsIndexed(search.users, key = { _, user -> "user-${user.id}" }) { index, user ->
                        ResultRow(
                            user,
                            index,
                            search.users.size,
                            busy = user.id in state.busyIds,
                            onAdd = { actions.onAdd(user) },
                            onSend = { actions.onSendTo(user) },
                            menu = { actions.safetyMenu(SafetyUser(user.id, user.name)) },
                        )
                    }
                }
            }
            // Searching shows only results; requests wait until the field clears.
            if (state.requests.isNotEmpty() && state.search == UserSearch.Idle) {
                sectionHeader("requests", requestsTitle)
                itemsIndexed(state.requests, key = { _, request -> "request-${request.requestId}" }) { index, request ->
                    RequestRow(
                        request = request,
                        index = index,
                        count = state.requests.size,
                        busy = request.requestId in state.busyIds,
                        onAccept = { actions.onAccept(request) },
                        onDecline = { actions.onDecline(request) },
                        menu = { actions.safetyMenu(SafetyUser(request.fromUserId, request.fromName)) },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
            // Nothing typed: how adding works and your own @username to share, so the
            // screen is never an empty half (it follows the requests when there are some).
            if (state.search == UserSearch.Idle) {
                item(key = "invite") {
                    InviteCard(
                        firstTime = state.requests.isEmpty(),
                        username = username,
                        onShowCode = { showingCode = true },
                        modifier = Modifier
                            .padding(top = 16.dp)
                            .animateItem(),
                    )
                }
            }
        }
        }
    }
}

/**
 * How adding works, and your @username with My code and Share: a Cookie9 hero, a
 * headline, one sentence and the handle in a pill. [firstTime]: no requests waiting above it.
 */
@Composable
private fun InviteCard(firstTime: Boolean, username: String?, onShowCode: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val shareText = username?.let { stringResource(R.string.add_friends_share_text, it) }
    val shareLabel = username?.let { stringResource(R.string.add_friends_share_label, it) }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .fillMaxWidth()
            .background(scheme.surface, MaterialTheme.shapes.extraLarge)
            .padding(horizontal = 24.dp, vertical = 28.dp),
    ) {
        Box(
            Modifier
                .size(112.dp)
                .background(scheme.secondaryContainer, MaterialShapes.Cookie9Sided.toShape()),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.PersonSearch, contentDescription = null, tint = scheme.onSecondaryContainer, modifier = Modifier.size(44.dp))
        }
        Text(
            stringResource(if (firstTime) R.string.add_friends_idle_title else R.string.add_friends_more_title),
            style = MaterialTheme.typography.headlineSmallEmphasized,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(top = 20.dp)
                .semantics { heading() },
        )
        Text(
            stringResource(R.string.add_friends_idle_body),
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (username != null && shareText != null && shareLabel != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .padding(top = 20.dp)
                    .widthIn(max = 360.dp)
                    .fillMaxWidth()
                    .clip(CircleShape)
                    .background(scheme.surfaceContainerHigh)
                    .clickable(onClickLabel = shareLabel) {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, shareText)
                        context.startActivity(Intent.createChooser(send, null))
                    }
                    .semantics(mergeDescendants = true) { contentDescription = shareLabel }
                    .padding(start = 24.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.add_friends_your_username), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                    Text("@$username", style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(
                    onClick = onShowCode,
                    colors = IconButtonDefaults.iconButtonColors(containerColor = scheme.secondaryContainer, contentColor = scheme.onSecondaryContainer),
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(48.dp),
                ) {
                    Icon(Icons.Rounded.QrCode2, contentDescription = stringResource(R.string.add_friends_my_code))
                }
                Box(
                    Modifier
                        .size(48.dp)
                        .background(scheme.secondaryContainer, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, tint = scheme.onSecondaryContainer)
                }
            }
        }
    }
}

/** A search match: Add becomes Requested in place, then Friends once they accept. */
@Composable
private fun ResultRow(
    user: UserSearchResult,
    index: Int,
    count: Int,
    busy: Boolean,
    onAdd: () -> Unit,
    onSend: () -> Unit,
    menu: @Composable () -> Unit,
) {
    val haptics = rememberWhispHaptics()
    val motion = MaterialTheme.motionScheme
    SegmentedListItem(
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface),
        leadingContent = { Avatar(user.name, user.id, user.imageUrl, size = 48.dp) },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AnimatedContent(
                    targetState = user.relationship,
                    transitionSpec = {
                        (fadeIn(motion.defaultEffectsSpec()) + scaleIn(initialScale = 0.9f)) togetherWith
                            fadeOut(motion.fastEffectsSpec()) using
                            SizeTransform(clip = false) { _, _ -> motion.defaultSpatialSpec() }
                    },
                    label = "relationship",
                ) { relationship ->
                    when (relationship) {
                        Relationship.NONE -> Button(
                            onClick = {
                                haptics.confirm()
                                onAdd()
                            },
                            enabled = !busy,
                            shapes = ButtonDefaults.shapes(),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary),
                        ) {
                            if (busy) {
                                LoadingIndicator(color = Color.White, modifier = Modifier.size(20.dp))
                            } else {
                                Icon(Icons.Rounded.PersonAdd, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                            }
                            Text(stringResource(R.string.add_friends_add), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
                        }
                        Relationship.REQUEST_PENDING -> StatusChip(Icons.Rounded.Schedule, stringResource(R.string.add_friends_requested))
                        Relationship.FRIEND -> FilledTonalButton(onClick = onSend, shapes = ButtonDefaults.shapes()) {
                            Icon(Icons.Rounded.PhotoCamera, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                            Text(stringResource(R.string.friends_send_whisp), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
                        }
                    }
                }
                menu()
            }
        },
    ) { Text(user.name, style = MaterialTheme.typography.titleMedium) }
}

/** A settled state where a button was: tonal, not pressable, and read as text. */
@Composable
private fun StatusChip(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .heightIn(min = 40.dp)
            .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape)
            .padding(horizontal = 14.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(18.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

/**
 * Someone asking to be friends: their face and name, then Accept and Decline as a
 * connected button group spanning the card, so both labels fit at any text size.
 */
@Composable
private fun RequestRow(
    request: FriendRequest,
    index: Int,
    count: Int,
    busy: Boolean,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    menu: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberWhispHaptics()
    val shape = ListItemDefaults.segmentedShapes(index = index, count = count).shape
    Column(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, shape)
            .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(request.fromName, request.fromUserId, null, size = 48.dp)
            Column(
                Modifier
                    .weight(1f)
                    .padding(start = 16.dp)
                    .semantics(mergeDescendants = true) {},
            ) {
                Text(request.fromName, style = MaterialTheme.typography.titleMediumEmphasized)
                Text(
                    stringResource(R.string.add_friends_wants),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            menu()
        }
        ButtonGroup(
            overflowIndicator = {},
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, end = 12.dp),
        ) {
            customItem(
                buttonGroupContent = {
                    Button(
                        onClick = {
                            haptics.confirm()
                            onAccept()
                        },
                        enabled = !busy,
                        shapes = ButtonDefaults.shapes(ButtonGroupDefaults.connectedLeadingButtonShape, ButtonGroupDefaults.connectedLeadingButtonPressShape),
                        // The filled CTA is ember (white label on emberCta); Decline is a neutral tone beside it.
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                        Text(stringResource(R.string.add_friends_accept), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
                    }
                },
                menuContent = {},
            )
            customItem(
                buttonGroupContent = {
                    FilledTonalButton(
                        onClick = onDecline,
                        enabled = !busy,
                        shapes = ButtonDefaults.shapes(ButtonGroupDefaults.connectedTrailingButtonShape, ButtonGroupDefaults.connectedTrailingButtonPressShape),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                        Text(stringResource(R.string.add_friends_decline), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
                    }
                },
                menuContent = {},
            )
        }
    }
}
