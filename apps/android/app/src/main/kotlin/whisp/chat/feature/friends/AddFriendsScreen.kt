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
import androidx.compose.material.icons.rounded.HowToReg
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PersonSearch
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
    /** Report and block for a listed person (Expo `SafetyMenu`). */
    val safetyMenu: @Composable (SafetyUser) -> Unit = {},
)

@Composable
fun AddFriendsRoute(viewModel: AddFriendsViewModel, safety: UserSafetyViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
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
        actions = AddFriendsActions(
            onBack = onBack,
            onQueryChange = viewModel::setQuery,
            onRetry = viewModel::retrySearch,
            onAdd = viewModel::sendRequest,
            onAccept = viewModel::accept,
            onDecline = viewModel::decline,
            safetyMenu = { user -> SafetyMenuButton(user, safety) },
        ),
    )
}

@Composable
fun AddFriendsScreen(state: AddFriendsUiState, snackbarHostState: SnackbarHostState, actions: AddFriendsActions) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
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
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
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
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        LoadingIndicator(Modifier.size(56.dp))
                    }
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
                            menu = { actions.safetyMenu(SafetyUser(user.id, user.name)) },
                        )
                    }
                }
            }
            if (state.requests.isNotEmpty()) {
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
            } else if (state.search == UserSearch.Idle) {
                item(key = "empty") {
                    StatusPane(
                        icon = Icons.Rounded.PersonSearch,
                        title = stringResource(R.string.add_friends_idle_title),
                        body = stringResource(R.string.add_friends_idle_body),
                        heroShape = MaterialShapes.Clover4Leaf,
                        modifier = Modifier.padding(top = 32.dp),
                    )
                }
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
                        ) {
                            if (busy) {
                                LoadingIndicator(color = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(20.dp))
                            } else {
                                Icon(Icons.Rounded.PersonAdd, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                            }
                            Text(stringResource(R.string.add_friends_add), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
                        }
                        Relationship.REQUEST_PENDING -> StatusChip(Icons.Rounded.Schedule, stringResource(R.string.add_friends_requested))
                        Relationship.FRIEND -> StatusChip(Icons.Rounded.HowToReg, stringResource(R.string.add_friends_friends))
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
