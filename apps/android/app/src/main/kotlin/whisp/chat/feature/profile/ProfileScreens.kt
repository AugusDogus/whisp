package whisp.chat.feature.profile

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PhoneIphone
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.WarningAmber
import whisp.chat.data.AppUpdateState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import java.time.Instant
import whisp.chat.R
import whisp.chat.ui.app.LocalBarOverlap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.heightIn
import whisp.chat.BuildConfig
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.NotificationsActive
import whisp.chat.ui.components.SkeletonRows
import whisp.chat.core.Account
import whisp.chat.core.BlockedUser
import whisp.chat.core.DiscordProfile
import whisp.chat.core.RegisteredDevice
import whisp.chat.core.SafetyStatus
import whisp.chat.data.UiError
import whisp.chat.data.message
import whisp.chat.feature.groups.Load
import whisp.chat.feature.send.OutboxSummary
import whisp.chat.feature.send.PRIVACY_URL
import whisp.chat.feature.send.TERMS_URL
import whisp.chat.feature.send.openUrl
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.components.AvatarTone
import whisp.chat.ui.components.ConfirmDialog
import whisp.chat.ui.components.ErrorPane
import whisp.chat.ui.components.StatusPane
import whisp.chat.ui.components.relativeToNow
import whisp.chat.ui.components.sectionHeader
import whisp.chat.ui.theme.SignalHue
import whisp.chat.ui.theme.WhispTheme

private const val DISCORD_INVITE = "https://discord.gg/DkFmaDDqgW"

/** What this build is: Profile's About section and its "About this build" detail. */
data class BuildInfo(
    val version: String,
    val coreVersion: String,
    val bundle: String,
    val server: String,
    val cleartextAllowed: Boolean,
    val pushConfigured: Boolean,
    /** The EAS project push tokens belong to; null when not set. */
    val pushProject: String?,
    val contentPolicy: String,
    val debug: Boolean,
)

// ---------------------------------------------------------------- Shared settings layout

/**
 * A settings page: a small bar with its title and back arrow over a segmented
 * list. The Profile root ([onBack] null) has no bar: its card heads the page and
 * scrolls away with it.
 */
@Composable
fun SettingsScaffold(
    title: String,
    /** Null on a top-level root (Profile), which shows no bar. */
    onBack: (() -> Unit)?,
    snackbarHostState: SnackbarHostState? = null,
    /** Pull to refresh, when the page has it. */
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(rememberTopAppBarState())
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            if (onBack != null) {
                TopAppBar(
                    title = { Text(title) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
                        }
                    },
                    scrollBehavior = scrollBehavior,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                )
            }
        },
        snackbarHost = { snackbarHostState?.let { SnackbarHost(it) } },
    ) { padding ->
        val list = @Composable {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = padding.calculateTopPadding() + if (onBack == null) 8.dp else 0.dp,
                    bottom = padding.calculateBottomPadding() + LocalBarOverlap.current + 32.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                modifier = Modifier.fillMaxSize(),
                content = content,
            )
        }
        if (onRefresh != null) {
            androidx.compose.material3.pulltorefresh.PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) { list() }
        } else {
            list()
        }
    }
}

/** A row in a settings group: [index] and [count] give the segmented corner shapes. */
@Composable
fun SettingsRow(
    icon: ImageVector,
    label: String,
    index: Int,
    count: Int,
    onClick: (() -> Unit)? = null,
    supporting: String? = null,
    trailing: @Composable (() -> Unit)? = null,
    destructive: Boolean = false,
) {
    val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    val shapes = ListItemDefaults.segmentedShapes(index = index, count = count)
    val colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface)
    // A plain icon, as Android's own settings lists draw them.
    val leading: @Composable () -> Unit = {
        Icon(
            icon,
            contentDescription = null,
            tint = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
        )
    }
    val support: (@Composable () -> Unit)? = supporting?.let { { Text(it) } }
    if (onClick != null) {
        SegmentedListItem(
            onClick = onClick,
            shapes = shapes,
            colors = colors,
            leadingContent = leading,
            supportingContent = support,
            trailingContent = trailing,
        ) { Text(label, color = color) }
    } else {
        SegmentedListItem(
            shapes = shapes,
            colors = colors,
            leadingContent = leading,
            supportingContent = support,
            trailingContent = trailing,
        ) { Text(label, color = color) }
    }
}

@Composable
private fun Chevron() = Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)

@Composable
private fun External() = Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(20.dp))

// ---------------------------------------------------------------- Profile

data class ProfileNavigation(
    val onAccount: () -> Unit,
    val onBlocked: () -> Unit,
    val onDevices: () -> Unit,
    val onEncryption: () -> Unit,
    val onNotifications: () -> Unit,
    val onSending: () -> Unit = {},
    /** The Friends and Groups tiles open the Friends tab. */
    val onOpenFriends: () -> Unit = {},
)

@Composable
fun ProfileRoute(
    viewModel: ProfileViewModel,
    account: Account,
    build: BuildInfo,
    navigation: ProfileNavigation,
    autoSave: Boolean,
    onAutoSave: (Boolean) -> Unit,
    highlightAutoSave: Boolean,
    onHighlighted: () -> Unit,
    updateState: AppUpdateState = AppUpdateState.Idle,
    onStartUpdate: () -> Unit = {},
    onCompleteUpdate: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    val context = LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.loadSafety()
        viewModel.loadPreferences()
    }
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            when (message) {
                is ProfileMessage.Failed -> snackbar.showSnackbar(message.error.message(resources))
            }
        }
    }
    ProfileScreen(
        state = state,
        account = account,
        build = build,
        snackbarHostState = snackbar,
        navigation = navigation,
        autoSave = autoSave,
        onAutoSave = onAutoSave,
        allowReplays = state.allowReplays,
        onAllowReplays = viewModel::setAllowReplays,
        highlightAutoSave = highlightAutoSave,
        onHighlighted = onHighlighted,
        updateState = updateState,
        onStartUpdate = onStartUpdate,
        onCompleteUpdate = onCompleteUpdate,
        onRefresh = { viewModel.refresh() },
        onAcceptTerms = viewModel::acceptTerms,
        onSignOut = viewModel::signOut,
        onOpenUrl = context::openUrl,
    )
}

@Composable
fun ProfileScreen(
    state: ProfileUiState,
    account: Account,
    build: BuildInfo,
    snackbarHostState: SnackbarHostState,
    navigation: ProfileNavigation,
    onRefresh: () -> Unit,
    onAcceptTerms: () -> Unit,
    onSignOut: () -> Unit,
    onOpenUrl: (String) -> Unit,
    autoSave: Boolean = false,
    onAutoSave: (Boolean) -> Unit = {},
    allowReplays: Boolean = true,
    onAllowReplays: (Boolean) -> Unit = {},
    highlightAutoSave: Boolean = false,
    onHighlighted: () -> Unit = {},
    updateState: AppUpdateState = AppUpdateState.Idle,
    onStartUpdate: () -> Unit = {},
    onCompleteUpdate: () -> Unit = {},
) {
    var confirmSignOut by rememberSaveable { mutableStateOf(false) }
    val accountTitle = stringResource(R.string.profile_section_account)
    val appTitle = stringResource(R.string.profile_section_app)
    val supportTitle = stringResource(R.string.profile_support)
    val aboutTitle = stringResource(R.string.profile_section_about)
    var showingBuild by rememberSaveable { mutableStateOf(false) }
    val list = rememberLazyListState()
    val showTerms = state.safety is SafetyStatus.AcceptanceRequired || state.termsError != null
    val suspended = state.safety == SafetyStatus.Suspended
    // Card, Account heading and four rows, App heading, Notifications, plus optional rows.
    val autoSaveIndex = 8 + listOf(state.stats != null, showTerms, suspended, state.outbox != null).count { it }
    val pulse = remember { Animatable(0f) }
    val motion = WhispTheme.ambientMotion
    LaunchedEffect(highlightAutoSave, autoSaveIndex) {
        if (!highlightAutoSave) return@LaunchedEffect
        list.scrollToItem(autoSaveIndex, -list.layoutInfo.viewportSize.height / 4)
        if (motion) {
            // Position the list before the page comes into view, then pulse as it settles.
            delay(350)
            repeat(2) {
                pulse.animateTo(1f, tween(200))
                pulse.animateTo(0f, tween(480))
            }
        } else {
            pulse.snapTo(1f)
            delay(1400)
            pulse.snapTo(0f)
        }
        onHighlighted()
    }
    SettingsScaffold(
        stringResource(R.string.profile_title),
        onBack = null,
        snackbarHostState,
        // Your profile refreshes from Discord when it is stale; pulling down refreshes it now.
        refreshing = state.refreshing,
        onRefresh = onRefresh,
        listState = list,
    ) {
        item(key = "card") {
            val profile = (state.profile as? Load.Loaded)?.value
            // Your own profile: without a Discord banner or accent, the banner is your color, as Discord derives one.
            val ownColor = WhispTheme.brand.takeIf { WhispTheme.signalHue is SignalHue.Turned }
            DiscordProfileCard(
                profile = profile,
                id = account.id,
                fallbackName = account.name,
                fallbackImageUrl = account.imageUrl,
                fallbackUsername = account.discordUsername,
                ownColor = ownColor?.let { Brush.linearGradient(listOf(it.signal, it.signalDeep)) },
            )
        }
        state.stats?.let { stats ->
            item(key = "stats") { StatTiles(stats, navigation.onOpenFriends, Modifier.padding(top = 8.dp)) }
        }
        if (showTerms) {
            item(key = "terms") { TermsCallout(state.acceptingTerms, state.termsError, onAcceptTerms, onOpenUrl) }
        }
        if (suspended) {
            item(key = "suspended") { SuspendedNotice() }
        }
        state.outbox?.let { outbox ->
            item(key = "sending") { SendingRow(outbox, navigation.onSending) }
        }
        sectionHeader("account", accountTitle)
        item(key = "account") { SettingsRow(Icons.Rounded.AccountCircle, stringResource(R.string.profile_account), 0, 4, navigation.onAccount, trailing = { Chevron() }) }
        item(key = "blocked") { SettingsRow(Icons.Rounded.Block, stringResource(R.string.blocked_title), 1, 4, navigation.onBlocked, trailing = { Chevron() }) }
        item(key = "devices") { SettingsRow(Icons.Rounded.PhoneAndroid, stringResource(R.string.profile_devices), 2, 4, navigation.onDevices, trailing = { Chevron() }) }
        item(key = "encryption") { SettingsRow(Icons.Rounded.Key, stringResource(R.string.profile_encryption), 3, 4, navigation.onEncryption, trailing = { Chevron() }) }
        sectionHeader("app", appTitle)
        val appRowCount = if (updateState == AppUpdateState.Idle) 3 else 4
        item(key = "notifications") {
            SettingsRow(Icons.Rounded.Notifications, stringResource(R.string.profile_notifications), 0, appRowCount, navigation.onNotifications, trailing = { Chevron() })
        }
        item(key = "auto-save") {
            val colors = MaterialTheme.colorScheme
            val tint = if (highlightAutoSave) pulse.value else 0f
            SegmentedListItem(
                onClick = { onAutoSave(!autoSave) },
                modifier = Modifier.semantics {
                    role = Role.Switch
                    toggleableState = ToggleableState(autoSave)
                },
                shapes = ListItemDefaults.segmentedShapes(index = 1, count = appRowCount),
                colors = ListItemDefaults.segmentedColors(containerColor = lerp(colors.surface, colors.primaryContainer, tint)),
                leadingContent = { Icon(Icons.Rounded.PhotoLibrary, contentDescription = null) },
                supportingContent = { Text(stringResource(R.string.auto_save_summary)) },
                trailingContent = { ExpressiveSwitch(checked = autoSave) },
            ) { Text(stringResource(R.string.auto_save_label)) }
        }
        item(key = "allow-replays") {
            SegmentedListItem(
                onClick = { onAllowReplays(!allowReplays) },
                modifier = Modifier.semantics {
                    role = Role.Switch
                    toggleableState = ToggleableState(allowReplays)
                },
                shapes = ListItemDefaults.segmentedShapes(index = 2, count = appRowCount),
                colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface),
                leadingContent = { Icon(Icons.Rounded.Replay, contentDescription = null) },
                supportingContent = { Text(stringResource(R.string.allow_replays_summary)) },
                trailingContent = { ExpressiveSwitch(checked = allowReplays) },
            ) { Text(stringResource(R.string.allow_replays_label)) }
        }
        when (updateState) {
            AppUpdateState.Idle -> Unit
            is AppUpdateState.Available -> item(key = "app-update") {
                SettingsRow(
                    icon = Icons.Rounded.SystemUpdate,
                    label = stringResource(R.string.update_available_label),
                    index = 3,
                    count = appRowCount,
                    onClick = onStartUpdate,
                    supporting = stringResource(R.string.update_available_summary),
                    trailing = { Chevron() },
                )
            }
            AppUpdateState.Downloading -> item(key = "app-update") {
                SettingsRow(
                    icon = Icons.Rounded.SystemUpdate,
                    label = stringResource(R.string.update_downloading_label),
                    index = 3,
                    count = appRowCount,
                    trailing = { LoadingIndicator(Modifier.size(28.dp)) },
                )
            }
            AppUpdateState.Downloaded -> item(key = "app-update") {
                SettingsRow(
                    icon = Icons.Rounded.SystemUpdate,
                    label = stringResource(R.string.update_ready_label),
                    index = 3,
                    count = appRowCount,
                    onClick = onCompleteUpdate,
                    supporting = stringResource(R.string.update_ready_summary),
                    trailing = {
                        FilledTonalButton(
                            onClick = onCompleteUpdate,
                            shapes = ButtonDefaults.shapes(),
                        ) { Text(stringResource(R.string.update_restart_action)) }
                    },
                )
            }
        }
        sectionHeader("support", supportTitle)
        item(key = "discord") { SettingsRow(Icons.Rounded.Forum, stringResource(R.string.profile_discord), 0, 3, { onOpenUrl(DISCORD_INVITE) }, trailing = { External() }) }
        item(key = "tos") { SettingsRow(Icons.Rounded.Description, stringResource(R.string.terms_link), 1, 3, { onOpenUrl(TERMS_URL) }, trailing = { External() }) }
        item(key = "privacy") { SettingsRow(Icons.Rounded.Shield, stringResource(R.string.privacy_link), 2, 3, { onOpenUrl(PRIVACY_URL) }, trailing = { External() }) }
        item(key = "sign-out") {
            Box(Modifier.padding(top = 24.dp)) {
                SettingsRow(
                    Icons.AutoMirrored.Rounded.Logout,
                    stringResource(R.string.profile_sign_out),
                    0,
                    1,
                    onClick = { if (!state.signingOut) confirmSignOut = true },
                    destructive = true,
                    trailing = if (state.signingOut) {
                        { LoadingIndicator(Modifier.size(28.dp)) }
                    } else {
                        null
                    },
                )
            }
        }
        sectionHeader("about", aboutTitle)
        item(key = "version") {
            SettingsRow(
                Icons.Rounded.Info,
                stringResource(R.string.build_version),
                0,
                2,
                onClick = { showingBuild = true },
                supporting = build.version,
                trailing = { Chevron() },
            )
        }
        item(key = "core") { SettingsRow(Icons.Rounded.Memory, stringResource(R.string.build_core), 1, 2, supporting = build.coreVersion) }
        item(key = "e2e") {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 12.dp),
            ) {
                Icon(Icons.Rounded.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Text(
                    stringResource(R.string.build_e2e_footer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    if (showingBuild) BuildInfoSheet(build) { showingBuild = false }
    if (confirmSignOut) {
        ConfirmDialog(
            icon = Icons.AutoMirrored.Rounded.Logout,
            title = stringResource(R.string.profile_sign_out_title),
            body = stringResource(R.string.profile_sign_out_body),
            confirmLabel = stringResource(R.string.profile_sign_out),
            onConfirm = {
                confirmSignOut = false
                onSignOut()
            },
            onDismiss = { confirmSignOut = false },
        )
    }
}

/** The outbox at a glance: a spinner while anything is in flight, and what still needs you. */
@Composable
private fun SendingRow(outbox: OutboxSummary, onClick: () -> Unit) {
    Box(Modifier.padding(top = 8.dp)) {
        SettingsRow(
            icon = Icons.AutoMirrored.Rounded.Send,
            label = stringResource(R.string.sending_title),
            index = 0,
            count = 1,
            onClick = onClick,
            supporting = outbox.text(LocalResources.current),
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (outbox.sending > 0) LoadingIndicator(Modifier.size(28.dp))
                    Chevron()
                }
            },
        )
    }
}

/** Sharing is suspended: a calm notice, since receiving still works. */
@Composable
private fun SuspendedNotice() {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.padding(top = 12.dp),
    ) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Rounded.Block, contentDescription = null)
            Text(stringResource(R.string.profile_suspended), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** Everything about this build, for support: the same rows as iOS's Build Info. */
@Composable
private fun BuildInfoSheet(build: BuildInfo, onDismiss: () -> Unit) {
    val notSet = stringResource(R.string.build_not_set)
    val rows = listOf(
        stringResource(R.string.build_app_version) to build.version,
        stringResource(R.string.build_core) to build.coreVersion,
        stringResource(R.string.build_bundle) to build.bundle,
        stringResource(R.string.build_server) to build.server,
        stringResource(R.string.build_transport) to stringResource(if (build.cleartextAllowed) R.string.build_transport_cleartext else R.string.build_transport_https),
        stringResource(R.string.build_push_environment) to stringResource(if (build.pushConfigured) R.string.build_push_firebase else R.string.build_not_set),
        stringResource(R.string.build_push_project) to (build.pushProject ?: notSet),
        stringResource(R.string.build_content_policy) to build.contentPolicy,
        stringResource(R.string.build_configuration) to stringResource(if (build.debug) R.string.build_debug else R.string.build_release),
    )
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.profile_developer), style = MaterialTheme.typography.titleLargeEmphasized, modifier = Modifier.semantics { heading() })
            androidx.compose.foundation.text.selection.SelectionContainer {
                // Label over value: values such as the server URL are long, and side by
                // side they squeezed the labels into a column of letters.
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    rows.forEach { (label, value) ->
                        Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(value, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TermsCallout(accepting: Boolean, error: UiError?, onAccept: () -> Unit, onOpenUrl: (String) -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.padding(top = 12.dp),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Rounded.Gavel, contentDescription = null)
                Text(stringResource(R.string.terms_callout), style = MaterialTheme.typography.bodyLarge)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                androidx.compose.material3.TextButton(onClick = { onOpenUrl(TERMS_URL) }) { Text(stringResource(R.string.terms_link)) }
                androidx.compose.material3.TextButton(onClick = { onOpenUrl(PRIVACY_URL) }) { Text(stringResource(R.string.privacy_link)) }
            }
            error?.let {
                Text(it.message(), color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            Button(onClick = onAccept, enabled = !accepting, shapes = ButtonDefaults.shapes()) {
                if (accepting) {
                    val label = stringResource(R.string.terms_saving)
                    LoadingIndicator(Modifier.size(20.dp).semantics { contentDescription = label })
                } else {
                    Text(stringResource(R.string.terms_accept))
                }
            }
        }
    }
}

/**
 * The Discord profile: banner (or accent color), avatar with its decoration,
 * nameplate behind the name, server tag, and badges, like Expo's
 * `discord-profile-card.tsx`. Badges show Discord's artwork, or their label when
 * it has none (see [DiscordBadge]). [extra] sits under the badges (a friend's
 * streak, status and actions).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiscordProfileCard(
    profile: DiscordProfile?,
    id: String,
    fallbackName: String,
    fallbackImageUrl: String?,
    fallbackUsername: String?,
    /** The banner without a Discord banner or accent; null is the person's avatar tone. */
    ownColor: Brush? = null,
    extra: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {},
) {
    val cosmetics = profile?.cosmetics
    val accent = cosmetics?.accentColor?.let { Color(0xFF000000 or it.toLong()) }
    val name = profile?.name ?: fallbackName
    val username = profile?.username ?: fallbackUsername
    Card(
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
    ) {
        Box {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(120.dp)
                    .background(
                        accent?.let { Brush.linearGradient(listOf(it, it)) }
                            ?: ownColor
                            ?: fallbackBanner(id),
                    ),
            ) {
                cosmetics?.bannerUrl?.let { banner ->
                    AsyncImage(model = banner, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
            // The face sits centered on the banner's edge, the name and handle under it.
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 72.dp)
                    .size(96.dp),
                contentAlignment = Alignment.Center,
            ) {
                Avatar(
                    name = name,
                    id = id,
                    imageUrl = profile?.avatarUrl ?: fallbackImageUrl,
                    size = 88.dp,
                    shape = CircleShape,
                    modifier = Modifier.border(4.dp, MaterialTheme.colorScheme.surface, CircleShape),
                )
                cosmetics?.avatarDecorationUrl?.let { decoration ->
                    AsyncImage(model = decoration, contentDescription = null, modifier = Modifier.size(106.dp))
                }
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .clip(MaterialTheme.shapes.large),
        ) {
            cosmetics?.nameplateUrl?.let { plate ->
                AsyncImage(
                    model = plate,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alpha = 0.6f,
                    modifier = Modifier.matchParentSize(),
                )
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        name,
                        style = MaterialTheme.typography.headlineSmallEmphasized,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).semantics { heading() },
                    )
                    cosmetics?.guildTag?.let { tag ->
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.semantics(mergeDescendants = true) {},
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                tag.badgeUrl?.let { AsyncImage(model = it, contentDescription = null, modifier = Modifier.size(14.dp)) }
                                Text(
                                    tag.tag,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(start = 4.dp),
                                )
                            }
                        }
                    }
                }
                username?.let {
                    Text("@$it", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        val badges = cosmetics?.badges.orEmpty()
        if (badges.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            ) {
                badges.forEach { DiscordBadge(it) }
            }
        } else {
            Box(Modifier.height(8.dp))
        }
        extra()
    }
}

/**
 * No Discord banner or accent: the person's own avatar tone, deepened, so the
 * header is theirs and never borrows whisp's meaning colors.
 */
@Composable
private fun fallbackBanner(id: String): Brush {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val tone = AvatarTone.of(id)
    val (top, bottom, _) = if (dark) tone.dark else tone.light
    return Brush.linearGradient(listOf(top, bottom, if (dark) bottom else tone.dark.first))
}

/** Friends, groups and the top streak (only once there is one). Friends and Groups open Friends. */
@Composable
private fun StatTiles(stats: ProfileStats, onOpenFriends: () -> Unit, modifier: Modifier = Modifier) {
    Row(horizontalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap), modifier = modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        // A horizontal segmented group: outer ends round fully, inner edges stay tight.
        val outer = 24.dp
        val inner = 4.dp
        val streak = stats.bestStreak > 0
        StatTile(stats.friends, pluralStringResource(R.plurals.profile_stat_friends, stats.friends), null, RoundedCornerShape(outer, inner, inner, outer), onOpenFriends, Modifier.weight(1f))
        StatTile(
            stats.groups,
            pluralStringResource(R.plurals.profile_stat_groups, stats.groups),
            null,
            if (streak) RoundedCornerShape(inner) else RoundedCornerShape(inner, outer, outer, inner),
            onOpenFriends,
            Modifier.weight(1f),
        )
        if (streak) {
            StatTile(stats.bestStreak, stringResource(R.string.profile_stat_streak), Icons.Rounded.LocalFireDepartment, RoundedCornerShape(inner, outer, outer, inner), null, Modifier.weight(1f))
        }
    }
}

/** One stat: a tabular emphasized number over its label. */
@Composable
private fun StatTile(value: Int, label: String, icon: ImageVector?, shape: androidx.compose.ui.graphics.Shape, onClick: (() -> Unit)?, modifier: Modifier) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .fillMaxHeight()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 16.dp, horizontal = 8.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
            }
            Text(value.toString(), style = MaterialTheme.typography.headlineMediumEmphasized.copy(fontFeatureSettings = "tnum"))
        }
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Discord's public badge artwork, bundled so badges render offline: vector
 * drawables converted from the former Expo app's `assets/discord-badges` SVGs.
 */
private val DiscordBadgeArt = mapOf(
    "Discord Staff" to R.drawable.discord_badge_staff,
    "Partnered Server Owner" to R.drawable.discord_badge_partner,
    "HypeSquad Events" to R.drawable.discord_badge_hypesquad_events,
    "Bug Hunter Level 1" to R.drawable.discord_badge_bug_hunter_level_1,
    "HypeSquad Bravery" to R.drawable.discord_badge_hypesquad_bravery,
    "HypeSquad Brilliance" to R.drawable.discord_badge_hypesquad_brilliance,
    "HypeSquad Balance" to R.drawable.discord_badge_hypesquad_balance,
    "Early Nitro Supporter" to R.drawable.discord_badge_early_nitro_supporter,
    "Bug Hunter Level 2" to R.drawable.discord_badge_bug_hunter_level_2,
    "Early Verified Bot Developer" to R.drawable.discord_badge_early_verified_bot_developer,
    "Moderator Programs Alumni" to R.drawable.discord_badge_moderator_programs_alumni,
    "Active Developer" to R.drawable.discord_badge_active_developer,
)

/** A Discord badge's artwork, like Expo's `DiscordBadge`; unmapped labels stay text. */
@Composable
fun DiscordBadge(label: String) {
    val art = DiscordBadgeArt[label]
    if (art != null) {
        Image(painterResource(art), contentDescription = label, modifier = Modifier.size(24.dp))
    } else {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = CircleShape) {
            Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
        }
    }
}

// ---------------------------------------------------------------- Account

@Composable
fun AccountRoute(viewModel: AccountViewModel, account: Account, onBack: () -> Unit) {
    val delete by viewModel.delete.collectAsStateWithLifecycle()
    AccountScreen(account, delete, onBack, viewModel::deleteAccount)
}

@Composable
fun AccountScreen(account: Account, delete: DeleteState, onBack: () -> Unit, onDelete: () -> Unit) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    val infoTitle = stringResource(R.string.account_information)
    SettingsScaffold(stringResource(R.string.account_title), onBack) {
        item(key = "header") {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp),
            ) {
                Avatar(account.name, account.id, account.imageUrl, size = 96.dp)
                Text(account.name, style = MaterialTheme.typography.headlineSmallEmphasized, modifier = Modifier.padding(top = 12.dp))
                account.discordUsername?.let {
                    Text("@$it", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        sectionHeader("info", infoTitle)
        val username = account.discordUsername
        val rows = if (username != null) 3 else 2
        item(key = "name") { SettingsRow(Icons.Rounded.AccountCircle, stringResource(R.string.account_name), 0, rows, supporting = account.name) }
        if (username != null) {
            item(key = "user") { SettingsRow(Icons.Rounded.Forum, stringResource(R.string.account_username), 1, rows, supporting = "@$username") }
        }
        item(key = "provider") {
            SettingsRow(Icons.Rounded.Shield, stringResource(R.string.account_signed_in_with), rows - 1, rows, supporting = stringResource(R.string.account_discord))
        }
        item(key = "delete") {
            Box(Modifier.padding(top = 24.dp)) {
                SettingsRow(
                    Icons.Rounded.WarningAmber,
                    stringResource(R.string.account_delete),
                    0,
                    1,
                    onClick = { confirming = true },
                    destructive = true,
                    trailing = if (delete == DeleteState.Deleting) {
                        { LoadingIndicator(Modifier.size(28.dp)) }
                    } else {
                        null
                    },
                )
            }
        }
        item(key = "delete-footer") {
            Text(
                stringResource(R.string.account_delete_footer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp),
            )
        }
        if (delete is DeleteState.Failed) {
            item(key = "error") {
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .padding(16.dp)
                        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                ) {
                    Text(stringResource(R.string.account_delete_failed_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
                    Text(stringResource(R.string.account_delete_failed_body, delete.error.message()), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
    if (confirming) {
        DeleteAccountDialog(
            deleting = delete == DeleteState.Deleting,
            onConfirm = onDelete,
            onDismiss = { if (delete != DeleteState.Deleting) confirming = false },
        )
    }
    LaunchedEffect(delete) { if (delete is DeleteState.Failed) confirming = false }
}

@Composable
private fun DeleteAccountDialog(deleting: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    var typed by rememberSaveable { mutableStateOf("") }
    val word = stringResource(R.string.account_delete_confirm_word)
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text(stringResource(R.string.account_delete_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.account_delete_body))
                OutlinedTextField(value = typed, onValueChange = { typed = it }, singleLine = true, enabled = !deleting, label = { Text(word) })
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !deleting && typed.trim() == word,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
            ) { Text(stringResource(if (deleting) R.string.account_deleting else R.string.account_delete)) }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss, enabled = !deleting) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

// ---------------------------------------------------------------- Devices

@Composable
fun DevicesRoute(viewModel: DevicesViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            snackbar.showSnackbar(
                when (message) {
                    is DevicesMessage.Removed -> resources.getString(
                        R.string.devices_removed,
                        message.name ?: resources.getString(R.string.devices_unnamed),
                    )
                    is DevicesMessage.Failed -> message.error.message(resources)
                },
            )
        }
    }
    DevicesScreen(state, snackbar, onBack, viewModel::revoke, viewModel::load)
}

@Composable
fun DevicesScreen(
    state: DevicesUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onRevoke: (RegisteredDevice) -> Unit,
    onRetry: () -> Unit,
) {
    var confirm by remember { mutableStateOf<RegisteredDevice?>(null) }
    SettingsScaffold(stringResource(R.string.devices_title), onBack, snackbarHostState) {
        item(key = "intro") {
            Text(
                stringResource(R.string.devices_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 16.dp),
            )
        }
        when (val load = state.devices) {
            Load.Loading -> item(key = "loading") {
                SkeletonRows(stringResource(R.string.devices_loading), count = 2, faceShape = MaterialShapes.Circle.toShape())
            }
            is Load.Failed -> item(key = "failed") { ErrorPane(stringResource(R.string.devices_failed), load.error, onRetry) }
            is Load.Loaded -> itemsIndexed(load.value, key = { _, device -> device.id }) { index, device ->
                val name = device.name ?: stringResource(if (device.isCurrent) R.string.devices_this else R.string.devices_unnamed)
                val added = stringResource(R.string.devices_added, addedDate(device.createdAt))
                SettingsRow(
                    icon = if (name.contains("iphone", ignoreCase = true) || name.contains("ipad", ignoreCase = true)) Icons.Rounded.PhoneIphone else Icons.Rounded.Smartphone,
                    label = name,
                    index = index,
                    count = load.value.size,
                    supporting = if (device.isCurrent) "${stringResource(R.string.devices_this)} · $added" else added,
                    trailing = if (device.isCurrent) {
                        null
                    } else {
                        {
                            OutlinedButton(onClick = { confirm = device }, enabled = state.removing == null) {
                                if (state.removing == device.id) {
                                    LoadingIndicator(Modifier.size(20.dp))
                                } else {
                                    Text(stringResource(R.string.devices_remove))
                                }
                            }
                        }
                    },
                )
            }
        }
    }
    confirm?.let { device ->
        ConfirmDialog(
            icon = Icons.Rounded.Smartphone,
            title = stringResource(R.string.devices_remove_title, device.name ?: stringResource(R.string.devices_unnamed)),
            body = stringResource(R.string.devices_remove_body),
            confirmLabel = stringResource(R.string.devices_remove),
            onConfirm = {
                confirm = null
                onRevoke(device)
            },
            onDismiss = { confirm = null },
        )
    }
}

/** "Dec 1, 2026": when a device was added, in the reader's locale. */
private fun addedDate(at: Instant): String =
    java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
        .withZone(java.time.ZoneId.systemDefault())
        .format(at)

// ---------------------------------------------------------------- Encryption recovery

@Composable
fun EncryptionRecoveryRoute(viewModel: EncryptionRecoveryViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    EncryptionRecoveryScreen(state, onBack, viewModel::start, viewModel::confirm, viewModel::cancel)
}

@Composable
fun EncryptionRecoveryScreen(
    state: EncryptionResetState,
    onBack: () -> Unit,
    onStart: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    SettingsScaffold(stringResource(R.string.encryption_title), onBack) {
        item(key = "card") {
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Box(
                        Modifier
                            .size(64.dp)
                            .clip(MaterialShapes.Cookie7Sided.toShape())
                            .background(MaterialTheme.colorScheme.secondaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (state == EncryptionResetState.Done) Icons.Rounded.Verified else Icons.Rounded.Key,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    val done = state == EncryptionResetState.Done
                    Text(
                        stringResource(if (done) R.string.encryption_done else R.string.encryption_heading),
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(stringResource(if (done) R.string.encryption_done_body else R.string.encryption_body), style = MaterialTheme.typography.bodyMedium)
                    if (!done) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
                            Text(stringResource(R.string.encryption_warning), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(20.dp))
                            Text(stringResource(R.string.encryption_unaffected), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    val problem = when (state) {
                        EncryptionResetState.Changed -> stringResource(R.string.encryption_changed_title) to stringResource(R.string.encryption_changed_body)
                        is EncryptionResetState.Failed -> stringResource(R.string.encryption_failed_title) to stringResource(R.string.encryption_failed_body, state.error.message())
                        else -> null
                    }
                    problem?.let { (title, body) ->
                        Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
                            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    if (!done) {
                        val busy = state == EncryptionResetState.Previewing || state == EncryptionResetState.Resetting
                        Button(
                            onClick = onStart,
                            enabled = !busy,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.fillMaxWidth().height(ButtonDefaults.MediumContainerHeight),
                        ) {
                            if (busy) {
                                LoadingIndicator(color = MaterialTheme.colorScheme.onError, modifier = Modifier.size(28.dp))
                            } else {
                                Text(stringResource(R.string.encryption_reset))
                            }
                        }
                    }
                }
            }
        }
    }
    if (state is EncryptionResetState.Confirm) {
        ConfirmDialog(
            icon = Icons.Rounded.Key,
            title = stringResource(R.string.encryption_confirm_title),
            body = if (state.unsentWhisps > 0) {
                pluralStringResource(R.plurals.encryption_confirm_unsent, state.unsentWhisps, state.unsentWhisps)
            } else {
                stringResource(R.string.encryption_confirm_none)
            } + " " + stringResource(R.string.encryption_cant_undo),
            confirmLabel = stringResource(R.string.encryption_reset),
            onConfirm = onConfirm,
            onDismiss = onCancel,
        )
    }
}

// ---------------------------------------------------------------- Blocked accounts

@Composable
fun BlockedAccountsRoute(viewModel: BlockedAccountsViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { result ->
            result.fold(
                onSuccess = { user ->
                    val undo = snackbar.showSnackbar(
                        resources.getString(R.string.safety_unblocked, user.name),
                        actionLabel = resources.getString(R.string.action_undo),
                        duration = SnackbarDuration.Long,
                    )
                    if (undo == SnackbarResult.ActionPerformed) viewModel.undoUnblock(user)
                },
                onFailure = { error -> (error as? UiErrorException)?.let { snackbar.showSnackbar(it.error.message(resources)) } },
            )
        }
    }
    BlockedAccountsScreen(state, snackbar, onBack, viewModel::unblock, viewModel::load, viewModel::refresh)
}

@Composable
fun BlockedAccountsScreen(
    state: BlockedUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onUnblock: (BlockedUser) -> Unit,
    onRetry: () -> Unit,
    onRefresh: () -> Unit = {},
) {
    SettingsScaffold(stringResource(R.string.blocked_title), onBack, snackbarHostState, refreshing = state.refreshing, onRefresh = onRefresh) {
        when (val load = state.users) {
            // Short enough to need no placeholder: the page stays empty until the list arrives.
            Load.Loading -> Unit
            is Load.Failed -> item(key = "failed") { ErrorPane(stringResource(R.string.blocked_failed), load.error, onRetry) }
            is Load.Loaded -> if (load.value.isEmpty()) {
                item(key = "empty") {
                    StatusPane(
                        icon = Icons.Rounded.Block,
                        title = stringResource(R.string.blocked_empty),
                        body = stringResource(R.string.blocked_empty_body),
                        modifier = Modifier.padding(top = 48.dp),
                    )
                }
            } else {
                itemsIndexed(load.value, key = { _, user -> user.id }) { index, user ->
                    SegmentedListItem(
                        shapes = ListItemDefaults.segmentedShapes(index = index, count = load.value.size),
                        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface),
                        leadingContent = { Avatar(user.name, user.id, user.imageUrl, size = 40.dp, shape = CircleShape) },
                        trailingContent = {
                            OutlinedButton(onClick = { onUnblock(user) }, enabled = state.unblocking == null) {
                                if (state.unblocking == user.id) LoadingIndicator(Modifier.size(20.dp)) else Text(stringResource(R.string.safety_unblock))
                            }
                        },
                        modifier = Modifier.animateItem(),
                    ) { Text(user.name) }
                }
                item(key = "footer") {
                    Text(
                        stringResource(R.string.blocked_footer),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp),
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Notifications

@Composable
fun NotificationSettingsRoute(
    viewModel: NotificationSettingsViewModel,
    pushConfigured: Boolean,
    onNotificationsGranted: () -> Unit,
    onBack: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    fun granted() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    var permitted by remember { mutableStateOf(granted()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { permitted = granted() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { result ->
        permitted = result
        if (result) {
            onNotificationsGranted()
        } else {
            // Denied for good: only system settings can turn it back on.
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
            )
        }
    }
    NotificationSettingsScreen(
        state = state,
        permitted = permitted,
        pushConfigured = pushConfigured,
        onBack = onBack,
        onTurnOn = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            }
        },
        onMessages = viewModel::setMessages,
        onFriendActivity = viewModel::setFriendActivity,
        onRetry = viewModel::load,
    )
}

@Composable
fun NotificationSettingsScreen(
    state: NotificationsUiState,
    permitted: Boolean,
    pushConfigured: Boolean,
    onBack: () -> Unit,
    onTurnOn: () -> Unit,
    onMessages: (Boolean) -> Unit,
    onFriendActivity: (Boolean) -> Unit,
    onRetry: () -> Unit,
    /** Whether the system can still ask (Android 13+); otherwise the button opens settings. */
    canAsk: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
) {
    val notifyTitle = stringResource(R.string.notifications_section)
    SettingsScaffold(stringResource(R.string.notifications_title), onBack) {
        // On: just the toggles. Off: the one thing to fix first.
        if (!permitted) {
            item(key = "hero") { NotificationsHero(canAsk = canAsk, onTurnOn = onTurnOn, modifier = Modifier.animateItem()) }
        }
        sectionHeader("notify", notifyTitle)
        when (val load = state.preferences) {
            Load.Loading -> item(key = "loading") {
                SkeletonRows(stringResource(R.string.notifications_loading), count = 2, faceShape = MaterialShapes.Circle.toShape())
            }
            is Load.Failed -> item(key = "failed") { ErrorPane(stringResource(R.string.notifications_failed), load.error, onRetry) }
            is Load.Loaded -> {
                val prefs = load.value
                item(key = "messages") {
                    SettingsRow(
                        Icons.Rounded.Notifications,
                        stringResource(R.string.notifications_messages),
                        0,
                        2,
                        onClick = { onMessages(!prefs.messages) },
                        supporting = stringResource(R.string.notifications_messages_body),
                        trailing = { ExpressiveSwitch(checked = prefs.messages) },
                    )
                }
                item(key = "friends") {
                    SettingsRow(
                        Icons.Rounded.AccountCircle,
                        stringResource(R.string.notifications_friends),
                        1,
                        2,
                        onClick = { onFriendActivity(!prefs.friendActivity) },
                        supporting = stringResource(R.string.notifications_friends_body),
                        trailing = { ExpressiveSwitch(checked = prefs.friendActivity) },
                    )
                }
            }
        }
        state.error?.let { error ->
            item(key = "error") {
                Text(error.message(), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        if (state.preferences is Load.Loaded) {
            item(key = "footer") {
                Text(
                    stringResource(R.string.notifications_footer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp),
                )
            }
        }
        // A developer note: release builds always have push configured.
        if (!pushConfigured && BuildConfig.DEBUG) {
            item(key = "unavailable") {
                Text(
                    stringResource(R.string.notifications_push_unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}

/** Notifications are off: a state to fix, not an alarm (spec 6). A round tile, one sentence and the fix. */
@Composable
private fun NotificationsHero(canAsk: Boolean, onTurnOn: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .padding(top = 8.dp, bottom = 8.dp)
            .fillMaxWidth()
            .background(scheme.surface, MaterialTheme.shapes.extraLarge)
            .padding(horizontal = 24.dp, vertical = 28.dp),
    ) {
        Box(
            Modifier
                .size(96.dp)
                .clip(CircleShape)
                .background(scheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.NotificationsOff, contentDescription = null, tint = scheme.onSecondaryContainer, modifier = Modifier.size(40.dp))
        }
        Text(
            stringResource(R.string.notifications_permission_off),
            style = MaterialTheme.typography.headlineSmallEmphasized,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(top = 20.dp)
                .semantics { heading() },
        )
        Text(
            stringResource(R.string.notifications_permission_body),
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
        Button(
            onClick = onTurnOn,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier
                .padding(top = 20.dp)
                .heightIn(min = 48.dp),
        ) {
            Text(stringResource(if (canAsk) R.string.notifications_turn_on else R.string.notifications_open_settings), fontWeight = FontWeight.Bold)
        }
    }
}

/** A read-only switch for a row that toggles on click, with a check or a cross on its thumb. */
@Composable
private fun ExpressiveSwitch(checked: Boolean) {
    Switch(
        checked = checked,
        onCheckedChange = null,
        thumbContent = {
            Icon(
                if (checked) Icons.Rounded.Check else Icons.Rounded.Close,
                contentDescription = null,
                modifier = Modifier.size(SwitchDefaults.IconSize),
            )
        },
    )
}
