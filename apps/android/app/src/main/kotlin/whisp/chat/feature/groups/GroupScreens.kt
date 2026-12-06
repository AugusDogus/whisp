package whisp.chat.feature.groups

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import whisp.chat.R
import whisp.chat.core.Friend
import whisp.chat.core.GroupDetails
import whisp.chat.core.GroupMember
import whisp.chat.core.MediaKind
import whisp.chat.data.UiError
import whisp.chat.data.message
import whisp.chat.feature.friends.SearchField
import whisp.chat.feature.safety.SafetyMenuButton
import whisp.chat.feature.safety.SafetyMessage
import whisp.chat.feature.safety.SafetyPrompts
import whisp.chat.feature.safety.SafetyUser
import whisp.chat.feature.safety.UserSafetyViewModel
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.components.ConfirmDialog
import whisp.chat.ui.components.EncryptionRow
import whisp.chat.ui.components.ErrorPane
import whisp.chat.ui.components.StatusPane
import whisp.chat.ui.components.relativeToNow
import whisp.chat.ui.components.sectionHeader
import java.time.Instant

// ---------------------------------------------------------------- Group

@Composable
fun GroupRoute(
    viewModel: GroupViewModel,
    initialName: String,
    myId: String,
    autoOpenUnread: Boolean,
    onBack: () -> Unit,
    /** Opens the viewer on these senders' unread whisps, in order. */
    onOpen: (List<SenderWhisps>) -> Unit,
    onSend: () -> Unit,
    onSettings: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Unread whisps follow the core's group inbox; only details can be stale here.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.reloadDetails() }
    // Opened from a group row with unread whisps: show them right away, once.
    var autoOpened by rememberSaveable { mutableStateOf(!autoOpenUnread) }
    LaunchedEffect(state, autoOpened) {
        if (autoOpened || state.refreshing || state.details !is Load.Loaded) return@LaunchedEffect
        autoOpened = true
        val senders = state.bySender
        if (senders.isNotEmpty()) onOpen(senders)
    }
    GroupScreen(state, initialName, myId, onBack, viewModel::refresh, { sender -> onOpen(listOf(sender)) }, onSend, onSettings)
}

@Composable
fun GroupScreen(
    state: GroupUiState,
    initialName: String,
    myId: String,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpen: (SenderWhisps) -> Unit,
    onSend: () -> Unit,
    onSettings: () -> Unit,
    now: Instant = Instant.now(),
) {
    val details = (state.details as? Load.Loaded)?.value
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            MediumFlexibleTopAppBar(
                title = { Text(details?.name ?: initialName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                subtitle = details?.let { group ->
                    { Text(pluralStringResource(R.plurals.group_members, group.members.size, group.members.size)) }
                },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    IconButton(onClick = onSettings) {
                        Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.group_settings))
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
            ExtendedFloatingActionButton(
                onClick = onSend,
                icon = { Icon(Icons.Rounded.PhotoCamera, contentDescription = null) },
                text = { Text(stringResource(R.string.group_send)) },
            )
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = state.refreshing && details != null,
            onRefresh = onRefresh,
            modifier = Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding()),
        ) {
            when (val load = state.details) {
                Load.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(72.dp)) }
                is Load.Failed -> ErrorPane(stringResource(R.string.group_failed), load.error, onRefresh, Modifier.padding(top = 48.dp))
                is Load.Loaded -> GroupContent(load.value, state.bySender, myId, onOpen, now)
            }
        }
    }
}

@Composable
private fun GroupContent(group: GroupDetails, senders: List<SenderWhisps>, myId: String, onOpen: (SenderWhisps) -> Unit, now: Instant) {
    val unreadTitle = stringResource(R.string.group_unread)
    val membersTitle = stringResource(R.string.group_members_title)
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        modifier = Modifier.fillMaxSize(),
    ) {
        sectionHeader("members", membersTitle)
        item(key = "member-row") { MemberStrip(group.members, myId) }
        sectionHeader("unread", unreadTitle)
        if (senders.isEmpty()) {
            item(key = "none") {
                StatusPane(
                    icon = Icons.Rounded.Inbox,
                    title = stringResource(R.string.group_no_unread),
                    body = stringResource(R.string.group_no_unread_body),
                )
            }
        }
        itemsIndexed(senders, key = { _, sender -> "sender-${sender.senderId}" }) { index, sender ->
            val count = sender.items.size
            val video = sender.items.any { it.mediaKind == MediaKind.VIDEO }
            SegmentedListItem(
                onClick = { onOpen(sender) },
                shapes = ListItemDefaults.segmentedShapes(index = index, count = senders.size),
                colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface),
                leadingContent = { Avatar(sender.name, sender.senderId, sender.imageUrl, size = 44.dp, shape = CircleShape) },
                supportingContent = {
                    Text(
                        "${stringResource(if (video) R.string.activity_new_video else R.string.activity_new_whisp)} · " +
                            sender.items.last().receivedAt.relativeToNow(now),
                        color = if (video) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                    )
                },
                trailingContent = {
                    Surface(color = MaterialTheme.colorScheme.primary, shape = CircleShape) {
                        Text(
                            count.toString(),
                            style = MaterialTheme.typography.labelLargeEmphasized,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                },
                modifier = Modifier.animateItem(),
            ) { Text(sender.name, style = MaterialTheme.typography.titleMediumEmphasized) }
        }
    }
}

@Composable
private fun MemberStrip(members: List<GroupMember>, myId: String) {
    val you = stringResource(R.string.group_you)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
        items(members, key = { it.id }) { member ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.semantics(mergeDescendants = true) {},
            ) {
                Avatar(member.name, member.id, member.imageUrl, size = 52.dp)
                Text(
                    if (member.id == myId) you else member.name,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
    }
}

// ---------------------------------------------------------------- Settings

@Composable
fun GroupSettingsRoute(
    viewModel: GroupSettingsViewModel,
    myId: String,
    onBack: () -> Unit,
    onAddMembers: () -> Unit,
    onLeft: () -> Unit,
    safety: UserSafetyViewModel,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    SafetyPrompts(safety) { message ->
        when (message) {
            is SafetyMessage.Blocked -> {
                viewModel.load()
                snackbar.showSnackbar(resources.getString(R.string.safety_blocked, message.name))
            }
            SafetyMessage.Reported -> snackbar.showSnackbar(resources.getString(R.string.report_sent))
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.load() }
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            when (message) {
                GroupSettingsMessage.Renamed -> snackbar.showSnackbar(resources.getString(R.string.group_renamed))
                is GroupSettingsMessage.Left -> onLeft()
                is GroupSettingsMessage.Failed -> snackbar.showSnackbar(message.error.message(resources))
            }
        }
    }
    GroupSettingsScreen(
        state,
        myId,
        snackbar,
        onBack,
        viewModel::setName,
        viewModel::rename,
        onAddMembers,
        viewModel::leave,
        viewModel::load,
        safetyMenu = { user -> SafetyMenuButton(user, safety) },
    )
}

@Composable
fun GroupSettingsScreen(
    state: GroupSettingsUiState,
    myId: String,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onNameChange: (String) -> Unit,
    onRename: () -> Unit,
    onAddMembers: () -> Unit,
    onLeave: () -> Unit,
    onRetry: () -> Unit,
    /** Report and block for another member (Expo `SafetyMenu`). */
    safetyMenu: @Composable (SafetyUser) -> Unit = {},
) {
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            MediumFlexibleTopAppBar(
                title = { Text(stringResource(R.string.group_settings)) },
                navigationIcon = { BackButton(onBack) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        when (val load = state.details) {
            Load.Loading -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                LoadingIndicator(Modifier.size(72.dp))
            }
            is Load.Failed -> ErrorPane(stringResource(R.string.group_failed), load.error, onRetry, Modifier.padding(padding).padding(top = 48.dp))
            is Load.Loaded -> {
                val group = load.value
                val membersTitle = stringResource(R.string.group_members_title)
                val nameTitle = stringResource(R.string.group_name)
                LazyColumn(
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = padding.calculateTopPadding(),
                        bottom = padding.calculateBottomPadding() + 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                    modifier = Modifier.fillMaxSize().imePadding(),
                ) {
                    sectionHeader("name", nameTitle)
                    item(key = "name") {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = state.name,
                                onValueChange = onNameChange,
                                singleLine = true,
                                isError = state.name.isNotEmpty() && !GroupName.isValid(state.name),
                                supportingText = { Text("${state.name.trim().length} / ${GroupName.MAX}") },
                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { onRename() }),
                                modifier = Modifier.weight(1f),
                            )
                            FilledTonalButton(onClick = onRename, enabled = state.canRename, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(R.string.group_rename))
                            }
                        }
                    }
                    sectionHeader("members", membersTitle)
                    val rows = group.members.size + 1
                    item(key = "add") {
                        SegmentedListItem(
                            onClick = onAddMembers,
                            shapes = ListItemDefaults.segmentedShapes(index = 0, count = rows),
                            colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface),
                            leadingContent = { Icon(Icons.Rounded.PersonAdd, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                        ) { Text(stringResource(R.string.group_add_members), color = MaterialTheme.colorScheme.primary) }
                    }
                    itemsIndexed(group.members, key = { _, member -> member.id }) { index, member ->
                        SegmentedListItem(
                            shapes = ListItemDefaults.segmentedShapes(index = index + 1, count = rows),
                            colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface),
                            leadingContent = { Avatar(member.name, member.id, member.imageUrl, size = 40.dp, shape = CircleShape) },
                            supportingContent = if (member.id == group.createdById) {
                                { Text(stringResource(R.string.group_created_by)) }
                            } else {
                                null
                            },
                            trailingContent = if (member.id == myId) {
                                null
                            } else {
                                { safetyMenu(SafetyUser(member.id, member.name)) }
                            },
                        ) { Text(if (member.id == myId) "${member.name} (${stringResource(R.string.group_you)})" else member.name) }
                    }
                    state.encryption?.let { encryption ->
                        item(key = "encryption") {
                            EncryptionRow(
                                encryption = encryption,
                                nameOf = { id -> group.members.firstOrNull { it.id == id }?.name },
                                myId = myId,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                    item(key = "leave") {
                        Button(
                            onClick = { confirmLeave = true },
                            enabled = !state.leaving,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 24.dp)
                                .height(ButtonDefaults.MediumContainerHeight),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ExitToApp, contentDescription = null)
                            Text(stringResource(R.string.group_leave), modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
                if (confirmLeave) {
                    ConfirmDialog(
                        icon = Icons.AutoMirrored.Rounded.ExitToApp,
                        title = stringResource(R.string.group_leave_title, group.name),
                        body = stringResource(R.string.group_leave_body),
                        confirmLabel = stringResource(R.string.group_leave),
                        onConfirm = {
                            confirmLeave = false
                            onLeave()
                        },
                        onDismiss = { confirmLeave = false },
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Create / add members

@Composable
fun MemberPickerRoute(
    viewModel: MemberPickerViewModel,
    onBack: () -> Unit,
    onDone: (MemberPickerResult) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.results.collect(onDone) }
    MemberPickerScreen(
        state = state,
        creating = viewModel.mode == MemberPickerMode.Create,
        canSubmit = viewModel.canSubmit,
        onBack = onBack,
        onName = viewModel::setName,
        onQuery = viewModel::setQuery,
        onToggle = viewModel::toggle,
        onSubmit = viewModel::submit,
        onRetry = viewModel::load,
    )
}

@Composable
fun MemberPickerScreen(
    state: MemberPickerUiState,
    creating: Boolean,
    canSubmit: Boolean,
    onBack: () -> Unit,
    onName: (String) -> Unit,
    onQuery: (String) -> Unit,
    onToggle: (String) -> Unit,
    onSubmit: () -> Unit,
    onRetry: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            MediumFlexibleTopAppBar(
                title = { Text(stringResource(if (creating) R.string.group_create_title else R.string.group_add_members)) },
                navigationIcon = { BackButton(onBack) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.navigationBarsPadding().imePadding().padding(16.dp)) {
                    state.error?.let { ErrorLine(it) }
                    val height = ButtonDefaults.MediumContainerHeight
                    Button(
                        onClick = onSubmit,
                        enabled = canSubmit,
                        shapes = ButtonDefaults.shapesFor(height),
                        modifier = Modifier.fillMaxWidth().height(height),
                    ) {
                        if (state.submitting) {
                            LoadingIndicator(color = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(32.dp))
                        } else {
                            Icon(if (creating) Icons.Rounded.GroupAdd else Icons.Rounded.PersonAdd, contentDescription = null)
                            Text(
                                if (creating) {
                                    stringResource(R.string.group_create)
                                } else {
                                    pluralStringResource(R.plurals.group_add_button, state.selected.size.coerceAtLeast(1), state.selected.size)
                                },
                                style = ButtonDefaults.textStyleFor(height),
                                modifier = Modifier.padding(start = 12.dp),
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        val friendsTitle = stringResource(R.string.group_pick_members)
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (creating) {
                item(key = "name") {
                    OutlinedTextField(
                        value = state.name,
                        onValueChange = onName,
                        singleLine = true,
                        label = { Text(stringResource(R.string.group_name)) },
                        placeholder = { Text(stringResource(R.string.group_name_hint)) },
                        supportingText = { Text("${state.name.trim().length} / ${GroupName.MAX}") },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            item(key = "search") { SearchField(query = state.query, onQueryChange = onQuery) }
            when (val load = state.friends) {
                Load.Loading -> item(key = "loading") {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(56.dp)) }
                }
                is Load.Failed -> item(key = "failed") { ErrorPane(stringResource(R.string.friends_failed), load.error, onRetry) }
                is Load.Loaded -> {
                    val candidates = state.candidates
                    if (candidates.isEmpty() && state.query.isBlank()) {
                        item(key = "none") {
                            StatusPane(
                                icon = Icons.Rounded.PersonAdd,
                                title = stringResource(if (creating) R.string.send_no_friends_title else R.string.group_all_friends_in),
                            )
                        }
                    } else {
                        sectionHeader("friends", friendsTitle)
                        itemsIndexed(candidates, key = { _, friend -> friend.id }) { index, friend ->
                            PickRow(friend, friend.id in state.selected, index, candidates.size) { onToggle(friend.id) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PickRow(friend: Friend, checked: Boolean, index: Int, count: Int, onToggle: () -> Unit) {
    SegmentedListItem(
        checked = checked,
        onCheckedChange = { onToggle() },
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        leadingContent = { Avatar(friend.name, friend.id, friend.imageUrl, size = 44.dp) },
        trailingContent = {
            if (checked) Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        },
    ) { Text(friend.name, style = MaterialTheme.typography.titleMedium) }
}

@Composable
private fun ErrorLine(error: UiError) {
    Text(
        error.message(),
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier
            .padding(bottom = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}
