package whisp.chat.feature.friends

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
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.OutlinedIconButton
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
        LazyColumn(
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding() + 4.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = "search") {
                SearchField(
                    query = state.query,
                    onQueryChange = actions.onQueryChange,
                    placeholder = stringResource(R.string.add_friends_search),
                )
            }
            item(key = "hint") {
                Text(
                    stringResource(R.string.add_friends_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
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
                    sectionHeader("results", resultsTitle)
                    if (search.users.isEmpty()) {
                        item(key = "no-results") {
                            Text(
                                stringResource(R.string.add_friends_no_results, search.query),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(16.dp)
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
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
                        title = stringResource(R.string.add_friends_title),
                        body = stringResource(R.string.friends_empty_body),
                        modifier = Modifier.padding(top = 32.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ResultRow(
    user: UserSearchResult,
    index: Int,
    count: Int,
    busy: Boolean,
    onAdd: () -> Unit,
    menu: @Composable () -> Unit,
) {
    SegmentedListItem(
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface),
        leadingContent = { Avatar(user.name, user.id, user.imageUrl, size = 44.dp, shape = CircleShape) },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
            when (user.relationship) {
                Relationship.NONE -> Button(onClick = onAdd, enabled = !busy, shapes = ButtonDefaults.shapes()) {
                    Icon(Icons.Rounded.PersonAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.add_friends_add), modifier = Modifier.padding(start = 8.dp))
                }
                Relationship.REQUEST_PENDING -> FilledTonalButton(onClick = {}, enabled = false) {
                    Icon(Icons.Rounded.Schedule, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.add_friends_requested), modifier = Modifier.padding(start = 8.dp))
                }
                Relationship.FRIEND -> FilledTonalButton(onClick = {}, enabled = false) {
                    Icon(Icons.Rounded.HowToReg, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.add_friends_friends), modifier = Modifier.padding(start = 8.dp))
                }
            }
            menu()
            }
        },
    ) { Text(user.name, style = MaterialTheme.typography.titleMedium) }
}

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
    SegmentedListItem(
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface),
        leadingContent = { Avatar(request.fromName, request.fromUserId, null, size = 44.dp, shape = CircleShape) },
        supportingContent = { Text(stringResource(R.string.add_friends_wants)) },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
            // Connected icon buttons: accept leads, decline trails.
            ButtonGroup(
                overflowIndicator = {},
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                customItem(
                    buttonGroupContent = {
                        FilledIconButton(
                            onClick = onAccept,
                            enabled = !busy,
                            shapes = IconButtonDefaults.shapes(),
                            modifier = Modifier.size(width = 56.dp, height = 40.dp),
                        ) { Icon(Icons.Rounded.Check, contentDescription = stringResource(R.string.add_friends_accept)) }
                    },
                    menuContent = {},
                )
                customItem(
                    buttonGroupContent = {
                        OutlinedIconButton(
                            onClick = onDecline,
                            enabled = !busy,
                            shapes = IconButtonDefaults.shapes(),
                            modifier = Modifier.size(width = 48.dp, height = 40.dp),
                        ) { Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.add_friends_decline)) }
                    },
                    menuContent = {},
                )
            }
            menu()
            }
        },
        modifier = modifier,
    ) { Text(request.fromName, style = MaterialTheme.typography.titleMedium) }
}
