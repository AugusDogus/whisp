package whisp.chat.feature.groups

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import whisp.chat.R
import whisp.chat.ui.components.skeletonPulse
import whisp.chat.ui.components.SkeletonBar
import whisp.chat.ui.components.SkeletonRows
import whisp.chat.core.Friend
import whisp.chat.core.FriendActivity
import whisp.chat.core.GroupDetails
import whisp.chat.core.GroupHistoryEntry
import whisp.chat.core.GroupMember
import whisp.chat.core.GroupMemberAvatar
import whisp.chat.data.UiError
import whisp.chat.data.message
import whisp.chat.feature.friends.ActivityLine
import whisp.chat.feature.friends.SearchField
import whisp.chat.feature.profile.SettingsRow
import whisp.chat.feature.safety.SafetyMenuButton
import whisp.chat.feature.safety.SafetyMessage
import whisp.chat.feature.safety.SafetyPrompts
import whisp.chat.feature.safety.SafetyUser
import whisp.chat.feature.safety.UserSafetyViewModel
import whisp.chat.feature.send.Streak
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.components.AvatarRing
import whisp.chat.ui.components.ConfirmDialog
import whisp.chat.ui.components.CountBadge
import whisp.chat.ui.components.EmberCtaButton
import whisp.chat.ui.components.EncryptionRow
import whisp.chat.ui.components.ErrorPane
import whisp.chat.ui.components.GroupAvatar
import whisp.chat.ui.components.PersonEmberAvatar
import whisp.chat.ui.components.ReceiptGlyph
import whisp.chat.ui.components.SelectableFace
import whisp.chat.ui.components.StatusPane
import whisp.chat.ui.components.hearthGlow
import whisp.chat.ui.components.relativeToNow
import whisp.chat.ui.components.rememberWhispHaptics
import whisp.chat.ui.components.sectionHeader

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
    onOpenMember: (GroupMember) -> Unit = {},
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
    GroupScreen(state, initialName, myId, onBack, viewModel::refresh, { sender -> onOpen(listOf(sender)) }, onSend, onSettings, onOpenMember = onOpenMember)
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
    /** A member's face in the strip: their profile (never yours). */
    onOpenMember: (GroupMember) -> Unit = {},
) {
    val details = (state.details as? Load.Loaded)?.value
    val unread = state.unread.size
    val largeText = LocalDensity.current.fontScale >= 1.5f
    Scaffold(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .hearthGlow(unread),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { BackButton(onBack) },
                expandedHeight = 56.dp,
                actions = {
                    // A standard bar action, like the back arrow beside it.
                    IconButton(onClick = onSettings, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.group_settings))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
        bottomBar = {
            // Pinned where the thumb is: the one thing to do here is send to the group.
            Box(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                val sendToGroup = stringResource(R.string.group_send, details?.name ?: initialName)
                EmberCtaButton(
                    label = if (largeText) stringResource(R.string.friends_send_whisp) else sendToGroup,
                    icon = Icons.Rounded.PhotoCamera,
                    onClick = onSend,
                    modifier = Modifier.widthIn(max = 640.dp).semantics { contentDescription = sendToGroup },
                )
            }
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
                Load.Loading -> GroupSkeleton(rows = 2)
                is Load.Failed -> ErrorPane(stringResource(R.string.group_failed), load.error, onRefresh, Modifier.padding(top = 48.dp))
                is Load.Loaded -> GroupContent(load.value, state.bySender, state.recentHistory, myId, onOpen, onOpenMember, now, bottom = padding.calculateBottomPadding())
            }
        }
    }
}

@Composable
private fun GroupSkeleton(rows: Int, modifier: Modifier = Modifier) {
    val fill = MaterialTheme.colorScheme.surfaceContainerHighest
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .widthIn(max = 640.dp)
                .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(24.dp))
            SkeletonBar(width = 140.dp, color = fill, height = 24.dp, modifier = Modifier.skeletonPulse())
            Spacer(Modifier.height(10.dp))
            SkeletonBar(width = 80.dp, color = fill, modifier = Modifier.skeletonPulse())
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp), modifier = Modifier.padding(vertical = 24.dp)) {
                repeat(4) { Box(Modifier.size(44.dp).skeletonPulse().background(fill, CircleShape)) }
            }
            SkeletonRows(stringResource(R.string.group_loading), count = rows, face = 52.dp)
        }
    }
}

@Composable
private fun GroupContent(
    group: GroupDetails,
    senders: List<SenderWhisps>,
    recent: List<GroupHistoryEntry>,
    myId: String,
    onOpen: (SenderWhisps) -> Unit,
    onOpenMember: (GroupMember) -> Unit,
    now: Instant,
    bottom: Dp,
) {
    val unreadTitle = stringResource(R.string.group_unread)
    val recentTitle = stringResource(R.string.group_recent)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 0.dp, bottom = bottom + 16.dp),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        modifier = Modifier
            .widthIn(max = 640.dp)
            .fillMaxSize(),
    ) {
        item(key = "hero") { GroupHeader(group, myId, onOpenMember) }
        if (senders.isEmpty() && recent.isEmpty()) {
            item(key = "none") { NothingNewCard(group.name, Modifier.padding(top = 16.dp).animateItem()) }
        }
        if (senders.isNotEmpty()) {
            sectionHeader("unread", unreadTitle)
            itemsIndexed(senders, key = { _, sender -> "sender-${sender.senderId}" }) { index, sender ->
                val count = sender.items.size
                val newest = sender.items.last()
                val kind = newest.mediaKind
                val label = pluralStringResource(R.plurals.friends_rail_label, count, sender.name, count)
                SegmentedListItem(
                    onClick = { onOpen(sender) },
                    shapes = ListItemDefaults.segmentedShapes(index = index, count = senders.size),
                    colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface),
                    leadingContent = {
                        PersonEmberAvatar(sender.name, sender.senderId, sender.imageUrl, AvatarRing.Unread(count), size = 52.dp)
                    },
                    supportingContent = {
                        ActivityLine(FriendActivity.Received(kind, newest.receivedAt, unread = true, replayed = false), now)
                    },
                    trailingContent = { CountBadge(count) },
                    modifier = Modifier
                        .animateItem()
                        .semantics(mergeDescendants = true) { contentDescription = label },
                ) { Text(sender.name, style = MaterialTheme.typography.titleMediumEmphasized) }
            }
        }
        if (recent.isNotEmpty()) {
            sectionHeader("recent", recentTitle)
            itemsIndexed(recent, key = { _, entry -> "history-${entry.messageId}" }) { index, entry ->
                val title = if (entry.sentByMe) stringResource(R.string.group_you_title) else entry.senderName
                val time = entry.sentAt.relativeToNow(now)
                val status = if (entry.sentByMe) {
                    val viewers = entry.openedBy
                    when {
                        viewers.isEmpty() -> stringResource(R.string.activity_delivered)
                        viewers.size == 1 -> stringResource(R.string.group_opened_by_one, viewers[0].name.substringBefore(' '))
                        viewers.size == 2 -> stringResource(
                            R.string.group_opened_by_two,
                            viewers[0].name.substringBefore(' '),
                            viewers[1].name.substringBefore(' '),
                        )
                        else -> stringResource(
                            R.string.group_opened_by_count,
                            viewers.size,
                            entry.recipientCount.toInt().coerceAtLeast(viewers.size),
                        )
                    }
                } else {
                    stringResource(R.string.activity_received)
                }
                SegmentedListItem(
                    onClick = {},
                    enabled = false,
                    shapes = ListItemDefaults.segmentedShapes(index = index, count = recent.size),
                    colors = ListItemDefaults.segmentedColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        disabledContainerColor = MaterialTheme.colorScheme.surface,
                        disabledContentColor = MaterialTheme.colorScheme.onSurface,
                        disabledSupportingContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                    leadingContent = {
                        Avatar(entry.senderName, entry.senderId, entry.senderImageUrl, size = 44.dp, shape = CircleShape)
                    },
                    supportingContent = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ReceiptGlyph(
                                kind = entry.mediaKind,
                                sentByMe = entry.sentByMe,
                                opened = if (entry.sentByMe) entry.openedByAll else true,
                            )
                            Text(
                                "$status · $time",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    modifier = Modifier.animateItem(),
                ) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
    }
}

@Composable
private fun GroupHeader(group: GroupDetails, myId: String, onOpenMember: (GroupMember) -> Unit) {
    val strip = memberStrip(group.members, myId)
    val largeText = LocalDensity.current.fontScale >= 1.5f
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 24.dp, bottom = 12.dp),
    ) {
        Text(
            group.name,
            style = if (largeText) MaterialTheme.typography.titleLargeEmphasized else MaterialTheme.typography.headlineMediumEmphasized,
            textAlign = TextAlign.Center,
            maxLines = if (largeText) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .semantics { heading() },
        )
        Text(
            pluralStringResource(R.plurals.group_members, group.members.size, group.members.size),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            contentPadding = PaddingValues(horizontal = 8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 16.dp),
        ) {
            items(strip, key = { it.id }) { member ->
                val you = member.id == myId
                val label = if (you) stringResource(R.string.group_you) else member.name.substringBefore(' ')
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .then(if (largeText) Modifier.widthIn(min = 56.dp, max = 168.dp).padding(horizontal = 3.dp) else Modifier.width(64.dp))
                        .clip(MaterialTheme.shapes.medium)
                        .then(if (you) Modifier else Modifier.clickable(onClickLabel = member.name) { onOpenMember(member) })
                        .padding(vertical = 4.dp),
                ) {
                    Avatar(member.name, member.id, member.imageUrl, size = 44.dp, shape = CircleShape)
                    Text(
                        label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

/** Nothing waiting: a calm card, not an empty list. */
@Composable
private fun NothingNewCard(groupName: String, modifier: Modifier = Modifier) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.extraLarge)
            .padding(horizontal = 24.dp, vertical = 28.dp),
    ) {
        Box(
            Modifier
                .size(64.dp)
                .clip(MaterialShapes.Cookie9Sided.toShape())
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(R.drawable.whisp_flame),
                contentDescription = null,
                colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurfaceVariant),
                modifier = Modifier.height(40.dp),
            )
        }
        Text(
            stringResource(R.string.group_no_unread),
            style = MaterialTheme.typography.titleLargeEmphasized,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(top = 16.dp)
                .semantics { heading() },
        )
        Text(
            stringResource(R.string.group_no_unread_body_named, groupName),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp),
        )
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
                GroupSettingsMessage.Left -> onLeft()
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
                title = { Text((state.details as? Load.Loaded)?.value?.name ?: stringResource(R.string.group_settings)) },
                navigationIcon = { BackButton(onBack) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        when (val load = state.details) {
            Load.Loading -> GroupSkeleton(rows = 4, modifier = Modifier.padding(padding))
            is Load.Failed -> ErrorPane(stringResource(R.string.group_failed), load.error, onRetry, Modifier.padding(padding).padding(top = 48.dp))
            is Load.Loaded -> {
                val group = load.value
                val membersTitle = stringResource(R.string.group_members_title)
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                LazyColumn(
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = padding.calculateTopPadding(),
                        bottom = padding.calculateBottomPadding() + 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                    modifier = Modifier
                        .widthIn(max = 640.dp)
                        .fillMaxSize()
                        .imePadding(),
                ) {
                    item(key = "name") {
                        GroupNameCard(
                            group = group,
                            name = state.name,
                            canRename = state.canRename,
                            saving = state.saving,
                            onNameChange = onNameChange,
                            onRename = onRename,
                        )
                    }
                    sectionHeader("members", "$membersTitle · ${group.members.size}")
                    val rows = group.members.size + 1
                    item(key = "add") {
                        SettingsRow(Icons.Rounded.PersonAdd, stringResource(R.string.group_add_members), 0, rows, onAddMembers)
                    }
                    // You first, then the creator, then everyone else by name.
                    val ordered = group.members.sortedWith(
                        compareBy<GroupMember>({ it.id != myId }, { it.id != group.createdById }, { it.name.lowercase() }),
                    )
                    itemsIndexed(ordered, key = { _, member -> member.id }) { index, member ->
                        MemberRow(
                            member = member,
                            you = member.id == myId,
                            creator = member.id == group.createdById,
                            index = index + 1,
                            count = rows,
                            menu = { safetyMenu(SafetyUser(member.id, member.name)) },
                        )
                    }
                    state.encryption?.let { encryption ->
                        item(key = "encryption") {
                            EncryptionRow(
                                encryption = encryption,
                                nameOf = { id -> group.members.firstOrNull { it.id == id }?.name },
                                myId = myId,
                                modifier = Modifier.padding(top = 20.dp),
                            )
                        }
                    }
                    item(key = "leave") {
                        Box(Modifier.padding(top = 20.dp)) {
                            SettingsRow(
                                Icons.AutoMirrored.Rounded.ExitToApp,
                                stringResource(R.string.group_leave),
                                0,
                                1,
                                onClick = { if (!state.leaving) confirmLeave = true },
                                destructive = true,
                                trailing = if (state.leaving) {
                                    { LoadingIndicator(Modifier.size(28.dp)) }
                                } else {
                                    null
                                },
                            )
                        }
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

/**
 * The group's name, edited next to the member avatars. Save appears only when the
 * name changed and is valid; the counter only near the limit.
 */
@Composable
private fun GroupNameCard(
    group: GroupDetails,
    name: String,
    canRename: Boolean,
    saving: Boolean,
    onNameChange: (String) -> Unit,
    onRename: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val near = name.length >= GroupName.MAX - 12
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .background(scheme.surface, MaterialTheme.shapes.extraLarge)
            .padding(start = 16.dp, end = 12.dp, top = 16.dp, bottom = 12.dp),
    ) {
        GroupAvatar(
            members = group.members.map { GroupMemberAvatar(it.id, it.imageUrl, it.name) },
            size = 72.dp,
        )
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            TextField(
                value = name,
                onValueChange = onNameChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.headlineSmallEmphasized,
                label = { Text(stringResource(R.string.group_name)) },
                supportingText = if (near) {
                    { Text("${name.trim().length} / ${GroupName.MAX}") }
                } else {
                    null
                },
                isError = name.isNotEmpty() && !GroupName.isValid(name),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (canRename) onRename() }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    errorContainerColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            AnimatedVisibility(visible = canRename || saving) {
                FilledTonalButton(
                    onClick = onRename,
                    enabled = canRename,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.padding(start = 16.dp, top = 4.dp),
                ) {
                    if (saving) LoadingIndicator(Modifier.size(20.dp)) else Text(stringResource(R.string.group_rename))
                }
            }
        }
    }
}

/** A member: face, name, and quiet tags for you and whoever made the group. */
@Composable
private fun MemberRow(member: GroupMember, you: Boolean, creator: Boolean, index: Int, count: Int, menu: @Composable () -> Unit) {
    SegmentedListItem(
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface),
        leadingContent = { Avatar(member.name, member.id, member.imageUrl, size = 44.dp) },
        supportingContent = if (creator) {
            { Text(stringResource(R.string.group_created_by)) }
        } else {
            null
        },
        trailingContent = if (you) null else menu,
    ) {
        Text(
            if (you) stringResource(R.string.group_member_you, member.name) else member.name,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// ---------------------------------------------------------------- Create / add members

@Composable
fun MemberPickerRoute(
    viewModel: MemberPickerViewModel,
    onBack: () -> Unit,
    onDone: (MemberPickerResult) -> Unit,
    onAddFriends: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.results.collect(onDone) }
    val back = { if (!viewModel.back()) onBack() }
    androidx.activity.compose.BackHandler(enabled = state.step == PickerStep.Name) { viewModel.back() }
    MemberPickerScreen(
        state = state,
        creating = viewModel.mode == MemberPickerMode.Create,
        canSubmit = viewModel.canSubmit,
        onBack = back,
        onName = viewModel::setName,
        onQuery = viewModel::setQuery,
        onToggle = viewModel::toggle,
        onNext = viewModel::next,
        onSubmit = viewModel::submit,
        onRetry = viewModel::load,
        onAddFriends = onAddFriends,
    )
}

/**
 * Picking friends for a group. Creating takes two steps (pick, then name, as on
 * iOS); adding members is one. A live face preview says who is in so far.
 */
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
    onNext: () -> Unit = {},
    onAddFriends: () -> Unit = {},
) {
    val haptics = rememberWhispHaptics()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    val friends = (state.friends as? Load.Loaded)?.value.orEmpty()
    val chosen = state.selected.mapNotNull { id -> friends.firstOrNull { it.id == id } }
    val naming = creating && state.step == PickerStep.Name
    // Nobody to pick from at all: nothing to do here but add friends.
    val noFriends = creating && state.friends is Load.Loaded && friends.isEmpty()
    val count = state.selected.size
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            MediumFlexibleTopAppBar(
                title = {
                    Text(
                        stringResource(
                            when {
                                !creating -> R.string.group_add_members
                                naming -> R.string.group_name_title
                                else -> R.string.group_create_title
                            },
                        ),
                    )
                },
                subtitle = when {
                    !creating || noFriends -> null
                    naming -> { { Text(stringResource(R.string.group_step_two)) } }
                    count > 0 -> { { Text(pluralStringResource(R.plurals.group_selected, count, count)) } }
                    else -> { { Text(stringResource(R.string.group_step_one)) } }
                },
                navigationIcon = { BackButton(onBack) },
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
        bottomBar = {
            if (!noFriends) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(
                        Modifier
                            .navigationBarsPadding()
                            .imePadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        state.error?.let { ErrorLine(it) }
                        val height = ButtonDefaults.MediumContainerHeight
                        val picking = creating && !naming
                        Button(
                            onClick = {
                                haptics.confirm()
                                if (picking) onNext() else onSubmit()
                            },
                            enabled = if (picking) count > 0 else canSubmit,
                            shapes = ButtonDefaults.shapesFor(height),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = height),
                        ) {
                            if (state.submitting) {
                                LoadingIndicator(color = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(32.dp))
                            } else {
                                Text(
                                    when {
                                        // Disabled, it says what is missing rather than what it would do.
                                        count == 0 -> stringResource(R.string.group_pick_at_least_one)
                                        picking -> stringResource(R.string.group_next)
                                        naming && !GroupName.isValid(state.name) -> stringResource(R.string.group_name_first)
                                        naming -> stringResource(R.string.group_create)
                                        else -> pluralStringResource(R.plurals.group_add_button, count, count)
                                    },
                                    style = ButtonDefaults.textStyleFor(height),
                                )
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxSize(),
        ) {
            when {
                noFriends -> item(key = "no-friends") {
                    StatusPane(
                        icon = Icons.Rounded.GroupAdd,
                        title = stringResource(R.string.group_need_friends_title),
                        body = stringResource(R.string.group_need_friends_body),
                        actionLabel = stringResource(R.string.friends_add),
                        onAction = onAddFriends,
                        heroShape = MaterialShapes.Clover4Leaf,
                        modifier = Modifier.padding(top = 32.dp),
                    )
                }
                naming -> item(key = "name") { NewGroupCard(name = state.name, onName = onName, members = chosen) }
                else -> {
                    item(key = "preview") {
                        PickPreview(
                            members = chosen,
                            caption = when {
                                creating && chosen.isEmpty() -> stringResource(R.string.group_choose_members)
                                creating -> peopleAndYou(chosen)
                                chosen.isEmpty() -> stringResource(R.string.group_choose_to_add)
                                else -> pluralStringResource(R.plurals.group_adding, chosen.size, chosen.size)
                            },
                        )
                    }
                    pickList(state, creating, haptics, onQuery, onToggle, onRetry)
                }
            }
        }
        }
    }
}

/** The friends to pick from: search, then rows (or why there are none). */
private fun androidx.compose.foundation.lazy.LazyListScope.pickList(
    state: MemberPickerUiState,
    creating: Boolean,
    haptics: whisp.chat.ui.components.WhispHaptics,
    onQuery: (String) -> Unit,
    onToggle: (String) -> Unit,
    onRetry: () -> Unit,
) {
    val candidates = state.candidates
    val everyoneIn = !creating && state.friends is Load.Loaded && candidates.isEmpty() && state.query.isBlank()
    if (!everyoneIn) {
        item(key = "search") {
            SearchField(
                query = state.query,
                onQueryChange = onQuery,
                placeholder = stringResource(R.string.group_search_friends),
                modifier = Modifier.padding(top = 8.dp, bottom = 8.dp),
            )
        }
    }
    when (val load = state.friends) {
        Load.Loading -> item(key = "loading") {
            SkeletonRows(stringResource(R.string.friends_loading), Modifier.padding(top = 16.dp))
        }
        is Load.Failed -> item(key = "failed") { ErrorPane(stringResource(R.string.friends_failed), load.error, onRetry) }
        is Load.Loaded -> when {
            everyoneIn -> item(key = "everyone") {
                StatusPane(
                    icon = Icons.Rounded.Check,
                    title = stringResource(R.string.group_everyone_here_title),
                    body = stringResource(R.string.group_everyone_here_body, state.groupName.orEmpty()),
                    heroShape = MaterialShapes.Cookie9Sided,
                    heroSize = 120.dp,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
            candidates.isEmpty() -> item(key = "no-match") {
                StatusPane(
                    icon = Icons.Rounded.SearchOff,
                    title = stringResource(R.string.group_no_match, state.query.trim()),
                    heroShape = MaterialShapes.Cookie6Sided,
                    heroSize = 96.dp,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
            else -> itemsIndexed(candidates, key = { _, friend -> friend.id }) { index, friend ->
                PickRow(friend, friend.id in state.selected, index, candidates.size) {
                    haptics.toggle(friend.id !in state.selected)
                    onToggle(friend.id)
                }
            }
        }
    }
}

/** "maya, theo and you": first names, you last. */
@Composable
private fun peopleAndYou(members: List<Friend>): String =
    whisp.chat.feature.send.RecipientNames.list(
        LocalResources.current,
        members.map { it.name.substringBefore(' ') } + stringResource(R.string.encryption_you),
    )

/** Preview the selected members beside the count. */
@Composable
private fun PickPreview(members: List<Friend>, caption: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.extraLarge)
            .padding(16.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        GroupAvatar(members.map { GroupMemberAvatar(it.id, it.imageUrl, it.name) }, size = 56.dp)
        Text(caption, style = MaterialTheme.typography.titleMediumEmphasized, modifier = Modifier.weight(1f))
    }
}

/**
 * Step 2: the group taking shape, its avatars beside the name typed straight
 * into the card, and who is in it under that. The counter shows only near the limit.
 */
@Composable
private fun NewGroupCard(name: String, onName: (String) -> Unit, members: List<Friend>) {
    val scheme = MaterialTheme.colorScheme
    val near = name.length >= GroupName.MAX - 12
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 4.dp)
            .background(scheme.surface, MaterialTheme.shapes.extraLarge)
            .padding(horizontal = 16.dp, vertical = 24.dp),
    ) {
        GroupAvatar(
            members = members.map { GroupMemberAvatar(it.id, it.imageUrl, it.name) },
            size = 112.dp,
        )
        TextField(
            value = name,
            onValueChange = onName,
            singleLine = true,
            textStyle = MaterialTheme.typography.headlineSmallEmphasized.copy(textAlign = TextAlign.Center),
            placeholder = {
                Text(
                    stringResource(R.string.group_name_placeholder),
                    style = MaterialTheme.typography.headlineSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            supportingText = if (near) {
                { Text("${name.trim().length} / ${GroupName.MAX}", color = scheme.onSurfaceVariant) }
            } else {
                null
            },
            isError = name.isNotEmpty() && !GroupName.isValid(name),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                errorContainerColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                focusedIndicatorColor = scheme.primary,
            ),
            modifier = Modifier
                .padding(top = 16.dp)
                .fillMaxWidth(),
        )
        Text(
            peopleAndYou(members),
            style = MaterialTheme.typography.bodyLarge,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun PickRow(friend: Friend, checked: Boolean, index: Int, count: Int, onToggle: () -> Unit) {
    SegmentedListItem(
        checked = checked,
        onCheckedChange = { onToggle() },
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        colors = ListItemDefaults.segmentedColors(
            containerColor = MaterialTheme.colorScheme.surface,
            selectedContainerColor = MaterialTheme.colorScheme.surface,
            selectedContentColor = MaterialTheme.colorScheme.onSurface,
        ),
        leadingContent = {
            SelectableFace(selected = checked, size = 40.dp, background = MaterialTheme.colorScheme.surface) {
                Avatar(friend.name, friend.id, friend.imageUrl, size = 40.dp, shape = RectangleShape)
            }
        },
        supportingContent = if (friend.streak > 0u) {
            { Streak(friend.streak, atRisk = false) }
        } else {
            null
        },
    ) {
        Text(
            friend.name,
            style = if (checked) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.titleMedium,
        )
    }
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
