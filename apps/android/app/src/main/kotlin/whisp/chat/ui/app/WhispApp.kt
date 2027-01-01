package whisp.chat.ui.app

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalConfiguration
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import androidx.compose.runtime.DisposableEffect
import whisp.chat.feature.camera.LocalCameraController
import whisp.chat.feature.camera.CameraController
import whisp.chat.AppContainer
import whisp.chat.dev.DemoMode
import whisp.chat.BuildConfig
import whisp.chat.R
import whisp.chat.core.Account
import whisp.chat.core.AppUpdatePolicy
import whisp.chat.core.NotificationTarget
import whisp.chat.core.contentPolicyVersion
import whisp.chat.core.coreVersion
import whisp.chat.data.AppUpdateState
import whisp.chat.data.AutoSavePreference
import whisp.chat.data.inboxCountSnapshots
import whisp.chat.feature.auth.SignInRoute
import whisp.chat.feature.auth.SignInViewModel
import whisp.chat.feature.camera.AutoSaveDialog
import whisp.chat.feature.camera.CameraRoute
import whisp.chat.feature.camera.CameraViewModel
import whisp.chat.feature.friends.MlKitFriendCodeReader
import whisp.chat.feature.friends.AddFriendsRoute
import whisp.chat.feature.friends.AddFriendsViewModel
import whisp.chat.feature.friends.FriendsDetailPane
import whisp.chat.feature.friends.FriendProfileRoute
import whisp.chat.feature.friends.FriendProfileViewModel
import whisp.chat.feature.friends.FriendsNavigation
import whisp.chat.feature.friends.FriendsRoute
import whisp.chat.feature.friends.HistoryPages
import whisp.chat.feature.friends.LocalHistoryNavigation
import whisp.chat.feature.friends.HistorySource
import whisp.chat.feature.friends.FriendsViewModel
import whisp.chat.feature.groups.GroupRoute
import whisp.chat.feature.groups.GroupSettingsRoute
import whisp.chat.feature.groups.GroupSettingsViewModel
import whisp.chat.feature.groups.GroupViewModel
import whisp.chat.feature.groups.MemberPickerMode
import whisp.chat.feature.groups.MemberPickerResult
import whisp.chat.feature.groups.MemberPickerRoute
import whisp.chat.feature.groups.MemberPickerViewModel
import whisp.chat.feature.onboarding.OnboardingRoute
import whisp.chat.feature.onboarding.OnboardingViewModel
import whisp.chat.feature.onboarding.missingPermissions
import whisp.chat.feature.profile.AccountRoute
import whisp.chat.feature.profile.AccountViewModel
import whisp.chat.feature.profile.BlockedAccountsRoute
import whisp.chat.feature.profile.BlockedAccountsViewModel
import whisp.chat.feature.profile.BuildInfo
import whisp.chat.feature.profile.DevicesRoute
import whisp.chat.feature.profile.DevicesViewModel
import whisp.chat.feature.profile.EncryptionRecoveryRoute
import whisp.chat.feature.profile.EncryptionRecoveryViewModel
import whisp.chat.feature.profile.NotificationSettingsRoute
import whisp.chat.feature.profile.NotificationSettingsViewModel
import whisp.chat.feature.profile.ProfileNavigation
import whisp.chat.feature.profile.ProfileRoute
import whisp.chat.feature.profile.ProfileViewModel
import whisp.chat.feature.safety.UserSafetyViewModel
import whisp.chat.feature.send.SendScheduling
import whisp.chat.feature.send.SendTarget
import whisp.chat.feature.send.SendingRoute
import whisp.chat.feature.send.SendingViewModel
import whisp.chat.feature.viewer.ViewerExit
import whisp.chat.feature.viewer.ViewerItem
import whisp.chat.ui.components.BURN_MS
import whisp.chat.feature.viewer.ViewerRoute
import whisp.chat.feature.viewer.ViewerViewModel
import whisp.chat.feature.viewer.viewerBackdrop
import whisp.chat.media.MediaCaptionBurner
import whisp.chat.media.MediaStoreGallery
import whisp.chat.migration.MigrationNotice
import whisp.chat.observability.Screen
import whisp.chat.observability.TrackScreen
import whisp.chat.push.WhispNotifications
import whisp.chat.ui.components.StatusPane
import whisp.chat.ui.components.UpdateReadyBanner
import whisp.chat.ui.components.icon
import whisp.chat.data.UiError
import whisp.chat.data.message
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import whisp.chat.ui.components.SystemBarIcons
import whisp.chat.ui.theme.WhispTheme
import whisp.chat.ui.theme.LocalReduceMotion

@Composable
fun WhispApp(container: AppContainer) {
    val root = viewModel { RootViewModel(container.core, container.bootstrapper.startup) }
    val state by root.state.collectAsStateWithLifecycle()
    val updatePolicy by root.updatePolicy.collectAsStateWithLifecycle()
    val checkingUpdate by root.checkingUpdate.collectAsStateWithLifecycle()
    LaunchedEffect(root) { root.checkAppVersion() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { root.checkAppVersion() }
    val pendingNotification = container.notificationOpens.pending
    LaunchedEffect(pendingNotification) {
        if (pendingNotification?.target == NotificationTarget.UpdateRequired) {
            container.notificationOpens.cancel(pendingNotification)
            root.checkAppVersion()
        }
    }
    val requiredUpdate = updatePolicy as? AppUpdatePolicy.UpdateRequired
    if (requiredUpdate != null) {
        val context = LocalContext.current
        val immediateLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            root.checkAppVersion()
        }
        UpdateRequiredScreen(
            message = requiredUpdate.message,
            checking = checkingUpdate,
            onUpdate = {
                container.updates.startImmediateUpdate(immediateLauncher) {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(requiredUpdate.updateUrl)))
                    }
                }
            },
            onCheckAgain = root::checkAppVersion,
        )
        return
    }
    // Signed in, the graph below reports the screen from its back stack.
    Screen.of(state)?.let { TrackScreen(it) }
    val notices by container.migrationNotices.notices.collectAsStateWithLifecycle(emptyList())
    // Signed in: "sign in again" is done, also after a later sign-out.
    LaunchedEffect(state is AppState.SignedIn) {
        if (state is AppState.SignedIn) container.migrationNotices.dismiss(MigrationNotice.SignInAgain)
    }
    // Compose starts listening for window insets when something first reads them and
    // only gets them a frame or two later. Read them here, from the splash on, so the
    // camera's first frame already knows the gesture area: otherwise the bar and the
    // shutter start low and jump up when the insets arrive.
    WindowInsets.systemBars
    val motion = MaterialTheme.motionScheme
    val openingMessage = container.notificationOpens.pending?.isMessage == true
    AnimatedContent(
        targetState = state,
        contentKey = { current ->
            when (current) {
                is AppState.SignedIn -> "signed-in-${current.account.id}"
                else -> current::class
            }
        },
        transitionSpec = {
            if (initialState == AppState.Loading && openingMessage) {
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
            }
        },
        label = "app-state",
    ) { current ->
        when (current) {
            AppState.Loading -> if (openingMessage) Box(Modifier.fillMaxSize().viewerBackdrop()) else Splash()
            is AppState.StartupFailed -> {
                val signOutError by root.signOutError.collectAsStateWithLifecycle()
                StartupFailedScreen(current.error, signOutError, onSignOut = root::signOut, onRetry = container.bootstrapper::onForeground)
            }
            AppState.SignedOut -> SignInRoute(
                viewModel(viewModelStoreOwner = rememberScopedViewModelStoreOwner(AppState.SignedOut)) {
                    SignInViewModel(container.core, container.authCallbacks)
                },
                developerSignIn = container.developerSignIn,
                notices = MigrationNotice.signedOut(notices),
            )
            is AppState.SignedIn -> SignedInGraph(container, current.account, MigrationNotice.signedIn(notices, current.account.id))
        }
    }
    val onboarded by container.preferences.onboardingComplete.collectAsStateWithLifecycle()
    OpeningWhisp(container.notificationOpens, state, onboarded)
}

/** Shown when this build is below the server's minimum supported version. */
@Composable
fun UpdateRequiredScreen(
    message: String,
    checking: Boolean,
    onUpdate: () -> Unit,
    onCheckAgain: () -> Unit,
) {
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.safeDrawingPadding(), contentAlignment = Alignment.Center) {
            StatusPane(
                icon = Icons.Rounded.SystemUpdate,
                title = stringResource(R.string.update_required_title),
                body = message,
                heroShape = MaterialShapes.Sunny,
                heroSize = 120.dp,
                footer = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(top = 8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onCheckAgain,
                            enabled = !checking,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.update_required_retry))
                        }
                        Button(
                            onClick = onUpdate,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.update_required_action))
                        }
                    }
                },
            )
        }
    }
}

/**
 * whisp couldn't start: the cause, then Sign out and Try again. A locked phone
 * offers neither: unlocking it is the fix, and startup resumes on its own.
 */
@Composable
fun StartupFailedScreen(error: UiError, signOutError: UiError?, onSignOut: () -> Unit, onRetry: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.safeDrawingPadding(), contentAlignment = Alignment.Center) {
            StatusPane(
                icon = error.icon(),
                title = stringResource(R.string.startup_failed_title),
                body = error.message(),
                heroShape = MaterialShapes.Sunny,
                heroSize = 120.dp,
                footer = if (error == UiError.DeviceLocked) {
                    null
                } else {
                    {
                        signOutError?.let {
                            Text(it.message(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
                            OutlinedButton(onClick = onSignOut, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.profile_sign_out))
                            }
                            Button(onClick = onRetry, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.action_try_again))
                            }
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun Splash() {
    val label = stringResource(R.string.startup_loading)
    Surface(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = label },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(32.dp, Alignment.CenterVertically),
        ) {
            Image(
                painter = painterResource(R.drawable.whisp_flame),
                contentDescription = null,
                colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurface),
                modifier = Modifier.height(96.dp),
            )
            LoadingIndicator(Modifier.size(56.dp))
        }
    }
}

/** Account-scoped state shared by the signed-in screens. */
class SignedInViewModel(val autoSave: AutoSavePreference) : ViewModel() {
    /** Who the camera's next capture goes to, set when opening the camera for someone. */
    val cameraTarget = MutableStateFlow<SendTarget?>(null)
    // CameraViewModel can outlive a recreated activity and still clear the current target.
    val historyCamera = mutableStateOf(false)
}

@Composable
private fun SignedInGraph(container: AppContainer, account: Account, notices: List<MigrationNotice>) {
    // Entry view models are keyed by route ("Camera", "Friends"), so they must not
    // outlive this account's graph: a later sign-in gets fresh ones.
    val accountOwner = rememberScopedViewModelStoreOwner(account.id)
    val onboarded by container.preferences.onboardingComplete.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalViewModelStoreOwner provides accountOwner) {
        AnimatedContent(targetState = onboarded, label = "onboarding") { done ->
            if (done) {
                SignedInNavigation(container, account, notices)
            } else {
                TrackScreen(Screen.ONBOARDING)
                val context = LocalContext.current
                OnboardingRoute(
                    viewModel = viewModel {
                        // Only app-scoped state here: this view model outlives the composition.
                        OnboardingViewModel(container.core, missingPermissions(context)) {
                            container.preferences.completeOnboarding()
                        }
                    },
                    // App-scoped: this can be the last step, and leaving must not cancel it.
                    onNotificationsGranted = { container.applicationScope.launch { container.push.register() } },
                )
            }
        }
    }
}

/**
 * Leaving the app ends the viewing, so the viewer leaves the back stack before that is
 * saved. Restored after process death, it would open its whisps without a tap.
 * A recreated activity keeps the route: its closed view model is retained, and only
 * popping the entry there clears it. Otherwise opening the same whisps would find it closed.
 */
@Composable
internal fun PopViewerOnStop(navigator: Navigator, route: Route.Viewer) {
    val activity = LocalActivity.current
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (activity?.isChangingConfigurations != true) navigator.pop(route)
    }
}

@Composable
private fun SignedInNavigation(container: AppContainer, account: Account, notices: List<MigrationNotice>) {
    val graph = viewModel { SignedInViewModel(container.preferences.autoSave(account.id)) }
    var askAutoSave by rememberSaveable { mutableStateOf(false) }
    var highlightAutoSave by rememberSaveable { mutableStateOf(false) }
    val cameraStack = rememberNavBackStack(Route.Camera)
    val friendsStack = rememberNavBackStack(Route.Friends)
    val profileStack = rememberNavBackStack(Route.Profile)
    val selected = rememberSaveable { mutableStateOf(if (DemoMode.previewReceipts) TopLevel.Friends else TopLevel.Camera) }
    val navigator = remember(cameraStack, friendsStack, profileStack) {
        Navigator(
            stacks = mapOf(TopLevel.Camera to cameraStack, TopLevel.Friends to friendsStack, TopLevel.Profile to profileStack),
            current = selected,
            _cameraTarget = graph.cameraTarget,
            historyCamera = graph.historyCamera,
            openingMessage = { container.notificationOpens.pending?.isMessage == true },
        )
    }
    var reviewingCapture by remember { mutableStateOf(false) }
    var cameraImmersive by remember { mutableStateOf(false) }
    var friendProfileOpen by remember { mutableStateOf(false) }
    // Phones swipe between Friends, Camera and Profile (the Expo app's top tabs);
    // wider windows keep the rail and list-detail panes.
    val paged = LocalConfiguration.current.screenWidthDp < 600
    val pager = rememberPagerState(initialPage = navigator.topLevel.ordinal) { TopLevel.entries.size }
    val entries = if (paged) navigator.pagedEntries else navigator.entries
    val top = navigator.top
    if (askAutoSave && top == Route.Camera) {
        AutoSaveDialog(
            onEnable = {
                graph.autoSave.setEnabled(true)
                askAutoSave = false
            },
            onDismiss = { askAutoSave = false },
            onSettings = {
                askAutoSave = false
                highlightAutoSave = true
                navigator.settle(TopLevel.Profile)
            },
        )
    }
    val home = paged && navigator.atRoot
    TrackScreen(
        Screen.of(onboarded = true, top = top, hasCapture = reviewingCapture, friendProfileOpen = friendProfileOpen && top == Route.Friends),
    )
    val context = LocalContext.current
    // One camera for the signed-in graph, including overlapping navigation transitions.
    val cameraController = remember { CameraController(context.applicationContext) }
    DisposableEffect(cameraController) { onDispose { cameraController.release() } }
    // A tapped notification: refresh what it affects, then open what is still there.
    val opens = container.notificationOpens
    val notification = opens.pending
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Let an existing viewer release its media before a second tap can install another viewer.
    val closingViewer = notification?.isMessage == true && top is Route.Viewer
    LaunchedEffect(notification, lifecycle, account.id, closingViewer) {
        val request = notification ?: return@LaunchedEffect
        if (closingViewer) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            opens.resolve(request, account.id, navigator::openNotification)
        }
    }
    // On a cold start the notification window can disappear before the viewer's first draw.
    // Resolve the initial tap before mounting the camera or friends behind it. Keep an
    // existing navigation stack composed for warm taps, including any in-progress capture.
    var awaitingLaunch by remember { mutableStateOf(notification?.isMessage == true && !closingViewer) }
    if (awaitingLaunch) {
        if (notification?.isMessage == true) {
            Box(Modifier.fillMaxSize().viewerBackdrop())
            return
        }
        SideEffect { awaitingLaunch = false }
    }
    // A scanned or opened whisp://add/<username> link: that person on Add friends.
    val friendLink by container.friendLinks.collectAsStateWithLifecycle()
    LaunchedEffect(friendLink) {
        val username = friendLink ?: return@LaunchedEffect
        if (container.friendLinks.value != username) return@LaunchedEffect
        container.consumeFriendLink(username)
        navigator.openFromFriends(Route.AddFriends(username))
    }
    val updateState by container.updates.state.collectAsStateWithLifecycle()
    val updateLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        container.updates.onPromptResult(result.resultCode)
    }
    val idleForUpdate = !cameraImmersive && !reviewingCapture && !askAutoSave && top !is Route.Viewer && notification == null
    LaunchedEffect(updateState, idleForUpdate) {
        val available = updateState as? AppUpdateState.Available ?: return@LaunchedEffect
        if (available.autoPrompt && idleForUpdate) {
            container.updates.startUpdate(updateLauncher)
        }
    }
    var dismissedReadyBanner by rememberSaveable(updateState is AppUpdateState.Downloaded) { mutableStateOf(false) }
    val showReadyBanner = updateState is AppUpdateState.Downloaded && !dismissedReadyBanner && idleForUpdate
    val counts by remember(container.core) { container.core.inboxCountSnapshots() }.collectAsStateWithLifecycle(null)
    val unread = counts?.let { (it.directUnread + it.groupUnread).toInt() } ?: 0
    // How much of the camera page is in view: the bar and system icons blend with it.
    // Remembered so its readers' derived states (system icons, the bar's blur) are
    // not rebuilt on every recomposition here, including when a swipe settles.
    val cameraOnTop = !home && top is Route.Camera
    val overMedia = remember(home, cameraOnTop, pager) {
        {
            if (!home) {
                if (cameraOnTop) 1f else 0f
            } else {
                val position = pager.currentPage + pager.currentPageOffsetFraction
                (1f - abs(position - TopLevel.Camera.ordinal)).coerceIn(0f, 1f)
            }
        }
    }
    val historyCamera = navigator.composingFromHistory
    val chrome = when {
        top is Route.Viewer -> ChromeMode.Covered
        navigator.topLevel == TopLevel.Camera && (cameraImmersive || historyCamera) -> ChromeMode.Hidden
        home || navigator.topLevel == TopLevel.Camera -> ChromeMode.Paged
        else -> ChromeMode.Docked
    }
    // A bar tap (or anything that selects a destination) turns the pager; a swipe
    // that comes to rest selects where it landed. Off the home screen (a destination
    // opened over another tab, as Add friends from the camera) the pager isn't shown,
    // so it jumps there; animating would stop part way and come back half turned.
    LaunchedEffect(pager, navigator.topLevel, home) {
        val page = navigator.topLevel.ordinal
        if (pager.currentPage == page && pager.currentPageOffsetFraction == 0f) return@LaunchedEffect
        when {
            // Jumping also stops an animation left running when the pager was hidden.
            !home || historyCamera -> pager.scrollToPage(page)
            !pager.isScrollInProgress -> pager.animateScrollToPage(page)
        }
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { navigator.settle(TopLevel.entries[it]) }
    }
    // Dragging along the bar turns the pager.
    val scrubScope = rememberCoroutineScope()
    val scrub = remember(pager) {
        object : PagerScrub {
            override fun drag(pages: Float) {
                val info = pager.layoutInfo
                pager.dispatchRawDelta(pages * (info.pageSize + info.pageSpacing))
            }

            override fun release() {
                val nearest = (pager.currentPage + pager.currentPageOffsetFraction).roundToInt().coerceIn(0, TopLevel.entries.lastIndex)
                scrubScope.launch { pager.animateScrollToPage(nearest) }
            }
        }
    }
    // Camera, review (inside the camera route) and the viewer sit on dark media.
    // Isolated in its own composable so mid-swipe flips never recompose SignedInNavigation.
    MediaSystemBarIcons(isViewer = top is Route.Viewer, overMedia = overMedia)
    val motion = MaterialTheme.motionScheme
    val reduceMotion = LocalReduceMotion.current
    val selectedTabProvider = remember(home, pager, navigator) {
        { if (home) TopLevel.entries[pager.currentPage] else navigator.topLevel }
    }
    val pagePositionProvider: (() -> Float)? = remember(home, pager) {
        if (home) {
            { pager.currentPage + pager.currentPageOffsetFraction }
        } else {
            null
        }
    }
    HistoryPages(
        enabled = top == Route.Friends,
        composing = historyCamera,
        onProfile = { friend -> navigator.push(Route.Friends, Route.FriendProfile(friend.id, friend.name)) },
        onSendTo = navigator::openHistoryCamera.takeUnless { cameraImmersive },
        source = remember(container) { HistorySource(container.core) },
    ) {
    NavigationShell(
        selected = navigator.topLevel,
        selectedTab = selectedTabProvider,
        chrome = chrome,
        unreadCount = unread,
        account = account,
        onSelect = navigator::select,
        overMedia = overMedia,
        pagePosition = pagePositionProvider,
        scrub = scrub,
    ) {
    Box(Modifier.fillMaxSize()) {
    SharedTransitionLayout {
    CompositionLocalProvider(LocalSharedTransitionScope provides this) {
    // Medium and expanded windows: Friends and Profile sit beside what they opened.
    val listDetail = rememberListDetailSceneStrategy<NavKey>()
    val friendsListPane = remember(container, navigator) {
        Panes.friendsList {
            FriendsDetailPane(
                core = container.core,
                onViewWhisps = { unread, friends ->
                    val items = unread.map { item ->
                        val friend = friends.friends.firstOrNull { it.id == item.senderId }
                        ViewerItem(
                            item.deliveryId, item.senderId, item.senderName ?: friend?.name,
                            replyTo = friend?.takeIf { it.encryptionReady }?.let { SendTarget.Friend(it.id, it.name, it.imageUrl) },
                            senderImageUrl = friend?.imageUrl,
                            receivedAtMillis = item.receivedAt.toEpochMilli(),
                        )
                    }
                    if (items.isNotEmpty()) navigator.push(Route.Friends, Route.Viewer(items))
                },
                onOpenCamera = { navigator.select(TopLevel.Camera) },
            )
        }
    }
    // Not the navigation entry's: folding or unfolding swaps Route.Home and Route.Camera,
    // and the capture must survive that.
    val cameraOwner = checkNotNull(LocalViewModelStoreOwner.current) {
        "The camera needs the account's ViewModelStoreOwner; host SignedInNavigation in SignedInGraph."
    }
    val cameraRoot: @Composable () -> Unit = {
        CompositionLocalProvider(LocalCameraController provides cameraController) {
        CameraRoute(
            viewModel = viewModel(viewModelStoreOwner = cameraOwner) {
                CameraViewModel(
                    core = container.core,
                    captures = container.captures,
                    sends = if (DemoMode.previewReceipts) SendScheduling { _, _ -> } else container.sendScheduler,
                    target = navigator.cameraTarget,
                    clearTarget = navigator::clearCameraTarget,
                    captionBurner = MediaCaptionBurner(context.applicationContext),
                    gallery = MediaStoreGallery(context.applicationContext),
                    autoSave = { graph.autoSave.enabled.value },
                    friendCodes = MlKitFriendCodeReader(),
                )
            },
            account = account,
            sendNotices = container.sendNotices.notices,
            onOpenFriends = { navigator.select(TopLevel.Friends) },
            onManualSave = { if (graph.autoSave.consumePrompt()) askAutoSave = true },
            onCancel = navigator::cancelHistoryCamera.takeIf { historyCamera },
            // The pill's faces are newest first and the queue opens oldest first, so no
            // face flies from it: the viewer opens with the first sender's face centered.
            onOpenWhisps = { items -> navigator.push(Route.Camera, Route.Viewer(items)) },
            covered = notification?.isMessage == true,
            onAddFriends = { navigator.openFromFriends(Route.AddFriends()) },
            onAddFriend = { username -> navigator.openFromFriends(Route.AddFriends(username)) },
            initialLens = container.preferences.cameraLens,
            onLensChange = { lens -> container.preferences.cameraLens = lens },
            onReviewingChange = { reviewingCapture = it },
            onImmersiveChange = { cameraImmersive = it },
        )
        }
    }
    val friendsRoot: @Composable () -> Unit = {
        FriendsRoute(
            viewModel = viewModel { FriendsViewModel(container.core, container.refreshes, container.sendScheduler) },
            safety = viewModel { UserSafetyViewModel(container.core) },
            account = account,
            sendNotices = container.sendNotices.notices,
            navigation = FriendsNavigation(
                onOpenWhisps = { items, source -> navigator.push(Route.Friends, Route.Viewer(items, source)) },
                onOpenReplay = { friend, replayable, source ->
                    val reply = SendTarget.Friend(friend.id, friend.name, friend.imageUrl).takeIf { friend.encryptionReady }
                    val items = List(replayable.count.toInt().coerceAtLeast(1)) { i ->
                        ViewerItem(
                            deliveryId = "replay-${friend.id}-$i",
                            senderId = friend.id,
                            senderName = friend.name,
                            replyTo = reply,
                            senderImageUrl = friend.imageUrl,
                            receivedAtMillis = replayable.openedAt.toEpochMilli(),
                        )
                    }
                    navigator.push(Route.Friends, Route.Viewer(items, source, replaySenderId = friend.id))
                },
                onSendTo = { friend -> navigator.openCamera(SendTarget.Friend(friend.id, friend.name, friend.imageUrl)) },
                onSendToGroup = { group -> navigator.openCamera(SendTarget.Group(group.id, group.name)) },
                onOpenGroup = { group ->
                    navigator.push(Route.Friends, Route.Group(group.id, group.name, autoOpenUnread = group.unreadCount > 0u))
                },
                onGroupSettings = { group -> navigator.push(Route.Friends, Route.GroupSettings(group.id)) },
                onAddFriends = { navigator.push(Route.Friends, Route.AddFriends()) },
                onNewGroup = { navigator.push(Route.Friends, Route.CreateGroup) },
                onProfile = { friend -> navigator.push(Route.Friends, Route.FriendProfile(friend.id, friend.name)) },
            ),
            migrationNotices = notices,
            onDismissNotice = container.migrationNotices::dismiss,
            onFriendProfileChange = { friendProfileOpen = it },
            hasSeenReplayPrompt = { container.preferences.hasSeenReplayPrompt(account.id) },
            onReplayPromptSeen = { container.preferences.markReplayPromptSeen(account.id) },
        )
    }
    val profileRoot: @Composable () -> Unit = {
        val enabled by graph.autoSave.enabled.collectAsStateWithLifecycle()
        ProfileRoute(
            autoSave = enabled,
            onAutoSave = graph.autoSave::setEnabled,
            highlightAutoSave = highlightAutoSave && top == Route.Profile,
            onHighlighted = { highlightAutoSave = false },
            updateState = updateState,
            onStartUpdate = { container.updates.startUpdate(updateLauncher) },
            onCompleteUpdate = container.updates::completeUpdate,
            viewModel = viewModel {
                ProfileViewModel(container.core, account.id) { container.personalSignal.offer(account.id, it) }
            },
            account = account,
            build = remember(container.push.configured) {
                BuildInfo(
                    version = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    coreVersion = cachedCoreVersion,
                    bundle = BuildConfig.APPLICATION_ID,
                    server = BuildConfig.API_BASE_URL,
                    cleartextAllowed = BuildConfig.ALLOW_CLEARTEXT_API,
                    pushConfigured = container.push.configured,
                    pushProject = BuildConfig.EAS_PROJECT_ID.ifEmpty { null },
                    contentPolicy = cachedContentPolicyVersion,
                    debug = BuildConfig.DEBUG,
                )
            },
            navigation = ProfileNavigation(
                onAccount = { navigator.push(Route.Profile, Route.Account) },
                onBlocked = { navigator.push(Route.Profile, Route.BlockedAccounts) },
                onDevices = { navigator.push(Route.Profile, Route.Devices) },
                onEncryption = { navigator.push(Route.Profile, Route.EncryptionRecovery) },
                onNotifications = { navigator.push(Route.Profile, Route.Notifications) },
                onSending = { navigator.push(Route.Profile, Route.Sending) },
                onOpenFriends = { navigator.select(TopLevel.Friends) },
            ),
        )
    }
    NavDisplay(
        backStack = entries,
        sceneStrategies = listOf(listDetail),
        onBack = { navigator.back() },
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
            rememberBackCornerDecorator { !reduceMotion && navigator.change != NavChange.TopLevel },
        ),
        transitionSpec = {
            when {
                reduceMotion -> EnterTransition.None togetherWith ExitTransition.None
                navigator.change == NavChange.TopLevel -> TopLevelTransition(motion)
                else -> (slideInHorizontally(motion.defaultSpatialSpec()) { it / 4 } + fadeIn(motion.defaultEffectsSpec())) togetherWith
                    fadeOut(motion.fastEffectsSpec())
            }
        },
        popTransitionSpec = {
            when {
                reduceMotion -> EnterTransition.None togetherWith ExitTransition.None
                navigator.change == NavChange.TopLevel -> TopLevelTransition(motion)
                else -> fadeIn(motion.defaultEffectsSpec()) togetherWith
                    (slideOutHorizontally(motion.defaultSpatialSpec()) { it / 4 } + fadeOut(motion.fastEffectsSpec()))
            }
        },
        predictivePopTransitionSpec = {
            if (reduceMotion) {
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                fadeIn(motion.defaultEffectsSpec()) togetherWith scaleOut(targetScale = 0.9f) + fadeOut(motion.fastEffectsSpec())
            }
        },
        entryProvider = entryProvider {
            entry<Route.Home> {
                HomePager(
                    pager = pager,
                    swipeable = !cameraImmersive && !historyCamera,
                    onBack = navigator::back.takeIf { navigator.topLevel != TopLevel.Camera },
                ) { tab ->
                    when (tab) {
                        TopLevel.Friends -> friendsRoot()
                        TopLevel.Camera -> cameraRoot()
                        TopLevel.Profile -> profileRoot()
                    }
                }
            }
            entry<Route.Camera> { cameraRoot() }
            entry<Route.Friends>(metadata = friendsListPane) { friendsRoot() }
            entry<Route.FriendProfile>(metadata = Panes.friendsDetail) { route ->
                val history = LocalHistoryNavigation.current
                FriendProfileRoute(
                    viewModel = viewModel { FriendProfileViewModel(container.core, route.userId) },
                    safety = viewModel { UserSafetyViewModel(container.core) },
                    userId = route.userId,
                    name = route.name,
                    myId = account.id,
                    onBack = { navigator.pop(route) },
                    onOpenWhisps = { unread, friend ->
                        val name = friend?.name ?: route.name
                        val reply = friend?.takeIf { it.encryptionReady }?.let { SendTarget.Friend(it.id, it.name, it.imageUrl) }
                        val items = unread.map {
                            ViewerItem(
                                it.deliveryId, it.senderId, it.senderName ?: name,
                                replyTo = reply, senderImageUrl = friend?.imageUrl, receivedAtMillis = it.receivedAt.toEpochMilli(),
                            )
                        }
                        if (items.isNotEmpty()) navigator.push(route, Route.Viewer(items))
                    },
                    onSend = { navigator.openCamera(SendTarget.Friend(route.userId, route.name)) },
                    onHistory = { friend, filter ->
                        if (navigator.top == route && history != null) {
                            navigator.select(TopLevel.Friends)
                            history.open(friend, filter)
                        }
                    },
                    onGone = { navigator.pop(route) },
                )
            }
            entry<Route.AddFriends>(metadata = Panes.friendsDetail) { route ->
                AddFriendsRoute(
                    viewModel = viewModel { AddFriendsViewModel(container.core, account.discordUsername, route.username) },
                    safety = viewModel { UserSafetyViewModel(container.core) },
                    onBack = { navigator.pop(route) },
                    username = account.discordUsername,
                    onSendTo = { user ->
                        navigator.pop(route)
                        navigator.openCamera(SendTarget.Friend(user.id, user.name, user.imageUrl))
                    },
                )
            }
            entry<Route.Group>(metadata = Panes.friendsDetail) { route ->
                GroupRoute(
                    viewModel = viewModel { GroupViewModel(container.core, route.groupId) },
                    initialName = route.name,
                    myId = account.id,
                    onBack = { navigator.pop(route) },
                    autoOpenUnread = route.autoOpenUnread,
                    onOpen = { senders ->
                        val reply = SendTarget.Group(route.groupId, route.name)
                        val items = senders.flatMap { sender ->
                            sender.items.map {
                                ViewerItem(
                                    it.deliveryId, it.senderId, sender.name,
                                    replyTo = reply, senderImageUrl = sender.imageUrl, receivedAtMillis = it.receivedAt.toEpochMilli(),
                                )
                            }
                        }
                        navigator.push(route, Route.Viewer(items))
                    },
                    onSend = { navigator.openCamera(SendTarget.Group(route.groupId, route.name)) },
                    onSettings = { navigator.push(route, Route.GroupSettings(route.groupId)) },
                    onOpenMember = { member -> navigator.push(route, Route.FriendProfile(member.id, member.name)) },
                )
            }
            entry<Route.GroupSettings>(metadata = Panes.friendsDetail) { route ->
                GroupSettingsRoute(
                    viewModel = viewModel { GroupSettingsViewModel(container.core, route.groupId) },
                    myId = account.id,
                    onBack = { navigator.pop(route) },
                    onAddMembers = { navigator.push(route, Route.GroupAddMembers(route.groupId)) },
                    onLeft = navigator::leaveGroupScreens,
                    safety = viewModel { UserSafetyViewModel(container.core) },
                )
            }
            entry<Route.GroupAddMembers>(metadata = Panes.friendsDetail) { route ->
                MemberPickerRoute(
                    viewModel = viewModel { MemberPickerViewModel(container.core, MemberPickerMode.AddTo(route.groupId)) },
                    onBack = { navigator.pop(route) },
                    onDone = { navigator.pop(route) },
                )
            }
            entry<Route.CreateGroup>(metadata = Panes.friendsDetail) {
                MemberPickerRoute(
                    viewModel = viewModel { MemberPickerViewModel(container.core, MemberPickerMode.Create) },
                    onBack = { navigator.pop(Route.CreateGroup) },
                    onAddFriends = { navigator.replace(Route.CreateGroup, Route.AddFriends()) },
                    onDone = { result ->
                        if (result is MemberPickerResult.Created) {
                            navigator.replace(Route.CreateGroup, Route.Group(result.groupId, result.name))
                        }
                    },
                )
            }
            entry<Route.Profile>(metadata = Panes.profileList) { profileRoot() }
            entry<Route.Account>(metadata = Panes.profileDetail) {
                AccountRoute(
                    viewModel = viewModel { AccountViewModel(container.core, beforeDelete = { container.push.unregister() }) },
                    account = account,
                    onBack = { navigator.pop(Route.Account) },
                )
            }
            entry<Route.Sending>(metadata = Panes.profileDetail) {
                SendingRoute(viewModel { SendingViewModel(container.core, container.sendScheduler) }) { navigator.pop(Route.Sending) }
            }
            entry<Route.BlockedAccounts>(metadata = Panes.profileDetail) {
                BlockedAccountsRoute(viewModel { BlockedAccountsViewModel(container.core) }) { navigator.pop(Route.BlockedAccounts) }
            }
            entry<Route.Devices>(metadata = Panes.profileDetail) {
                DevicesRoute(viewModel { DevicesViewModel(container.core) }) { navigator.pop(Route.Devices) }
            }
            entry<Route.EncryptionRecovery>(metadata = Panes.profileDetail) {
                EncryptionRecoveryRoute(viewModel { EncryptionRecoveryViewModel(container.core) }) {
                    navigator.pop(Route.EncryptionRecovery)
                }
            }
            entry<Route.Notifications>(metadata = Panes.profileDetail) {
                NotificationSettingsRoute(
                    viewModel = viewModel { NotificationSettingsViewModel(container.core) },
                    pushConfigured = container.push.configured,
                    onNotificationsGranted = { container.applicationScope.launch { container.push.register() } },
                    onBack = { navigator.pop(Route.Notifications) },
                )
            }
            entry<Route.Viewer>(metadata = ViewerTransitions) { route ->
                PopViewerOnStop(navigator, route)
                ViewerRoute(
                    viewModel = viewModel {
                        val app = context.applicationContext
                        ViewerViewModel(
                            container.core,
                            route.items.map { it.deliveryId },
                            container.applicationScope,
                            replaySenderId = route.replaySenderId,
                        ) { id ->
                            WhispNotifications.dismissViewed(app, id)
                        }
                    },
                    items = route.items,
                    safety = viewModel { UserSafetyViewModel(container.core) },
                    onClosed = { navigator.pop(route) },
                    covered = closingViewer,
                    onReply = { target -> navigator.reply(route, target) },
                    source = route.source,
                )
            }
        },
    )
    }
    }
    AnimatedVisibility(
        visible = showReadyBanner,
        enter = slideInVertically(motion.defaultSpatialSpec()) { -it } + fadeIn(motion.defaultEffectsSpec()),
        exit = slideOutVertically(motion.defaultSpatialSpec()) { -it } + fadeOut(motion.fastEffectsSpec()),
        modifier = Modifier
            .align(Alignment.TopCenter)
            .statusBarsPadding()
            .padding(top = 72.dp, start = 16.dp, end = 16.dp),
    ) {
        UpdateReadyBanner(
            onRestart = container.updates::completeUpdate,
            onDismiss = { dismissedReadyBanner = true },
        )
    }
    }
    }
    }
}

private val cachedCoreVersion: String by lazy { coreVersion() }
private val cachedContentPolicyVersion: String by lazy { contentPolicyVersion() }

@Composable
private fun MediaSystemBarIcons(isViewer: Boolean, overMedia: () -> Float) {
    val iconsOverMedia by remember(overMedia) { derivedStateOf { overMedia() > 0.5f } }
    SystemBarIcons(overMedia = isViewer || iconsOverMedia)
}

/**
 * Friends, Camera and Profile side by side, swiped between as in the Expo app. The
 * navigation bar is drawn over every page; Friends and Profile end above it, and
 * the camera runs under it. [onBack], when set, returns to the camera from another root.
 */
@Composable
internal fun HomePager(
    pager: PagerState,
    swipeable: Boolean,
    onBack: (() -> Unit)?,
    page: @Composable (TopLevel) -> Unit,
) {
    BackHandler(enabled = onBack != null) { onBack?.invoke() }
    HorizontalPager(
        state = pager,
        userScrollEnabled = swipeable,
        // Keep all three roots mounted even at the ends. Otherwise returning to
        // Camera rebuilds the opposite tab mid-swipe. CameraPage owns its surface lifetime.
        beyondViewportPageCount = TopLevel.entries.lastIndex,
        key = { TopLevel.entries[it].name },
        modifier = Modifier.fillMaxSize(),
    ) { index ->
        val tab = TopLevel.entries[index]
        // Only a page on screen reacts to send notices, the volume shutter and new whisps.
        val inView by remember(index) {
            derivedStateOf { abs(pager.currentPage + pager.currentPageOffsetFraction - index) < 1f }
        }
        CompositionLocalProvider(LocalPageInView provides inView) {
            if (tab == TopLevel.Camera) {
                CameraPage(inView) { page(tab) }
            } else {
                // Replaying the entire pager in the scaled blur layer also moves the
                // camera's SurfaceView. Only one list can be on screen at a time.
                val blur = if (inView) LocalBarBackdrop.current else Modifier
                CompositionLocalProvider(LocalBarOverlap provides LocalNavigationBarSpace.current) {
                    Box(Modifier.fillMaxSize().then(blur)) { page(tab) }
                }
            }
        }
    }
}

private const val CAMERA_LINGER_MS = 5_000L

/**
 * The camera's chrome stays composed with the pager, so coming back never
 * rebuilds it. The camera itself is live ([LocalCameraLive]) only while the page
 * is in view and for a linger after: quick swipes keep the surface attached (an
 * open CameraX device still needs a new stream if its PreviewView goes).
 */
@Composable
private fun CameraPage(inView: Boolean, content: @Composable () -> Unit) {
    var retained by remember { mutableStateOf(inView) }
    LaunchedEffect(inView) {
        if (!inView) delay(CAMERA_LINGER_MS)
        retained = inView
    }
    // Prefetching a page must never start the camera.
    val live = inView || retained
    if (live) {
        val container = LocalPinnableContainer.current
        DisposableEffect(container) {
            val handle = container?.pin()
            onDispose { handle?.release() }
        }
    }
    // CameraX scales the surface wider than a tall screen. Keep that crop inside
    // this page, including while the preview is pinned just off screen.
    CompositionLocalProvider(LocalCameraLive provides live) {
        Box(Modifier.fillMaxSize().clipToBounds()) { content() }
    }
}

/**
 * List-detail roles for medium and expanded windows: Friends and Profile are
 * lists, each with its own scene, and what they open sits beside them. Compact
 * windows show one pane, as before.
 */
internal object Panes {
    /** Friends' list role; [placeholder] fills the detail pane until something is opened. */
    fun friendsList(placeholder: @Composable () -> Unit) = ListDetailSceneStrategy.listPane("friends") { placeholder() }
    val friendsDetail = ListDetailSceneStrategy.detailPane("friends")
    val profileList = ListDetailSceneStrategy.listPane("profile") { DetailPlaceholder(R.string.profile_detail_placeholder) }
    val profileDetail = ListDetailSceneStrategy.detailPane("profile")
}

/** The detail pane before anything is opened beside a list: the mark and one line. */
@Composable
private fun DetailPlaceholder(text: Int) {
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLow),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Box(
            Modifier
                .size(96.dp)
                .clip(MaterialShapes.Cookie9Sided.toShape())
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(R.drawable.whisp_flame),
                contentDescription = null,
                colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurfaceVariant),
                modifier = Modifier.height(56.dp),
            )
        }
        Text(
            stringResource(text),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Fade-through between top-level destinations. */
private fun TopLevelTransition(motion: MotionScheme): ContentTransform =
    (fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.96f)) togetherWith
        fadeOut(motion.fastEffectsSpec())

/**
 * The viewer opens dark from its first frame, over the screen it was opened from,
 * and the sender's face flies in from the avatar it was opened from (a shared
 * element). Fading it in would show the light window between the two screens.
 * It fades away rather than sliding; predictive back shrinks the media to 0.88.
 */
internal val ViewerTransitions: Map<String, Any> =
    NavDisplay.transitionSpec {
        ContentTransform(EnterTransition.None, ExitTransition.KeepUntilTransitionsFinished)
    } + NavDisplay.popTransitionSpec {
        when (ViewerExit.current) {
            // The last photo burns over the screen beneath, which is already in place;
            // the viewer goes once the burn has run.
            ViewerExit.BurnsAway -> ContentTransform(
                EnterTransition.None,
                fadeOut(tween(durationMillis = 120, delayMillis = BURN_MS)),
                targetContentZIndex = -1f,
            )
            ViewerExit.Plain -> ContentTransform(fadeIn(), fadeOut() + scaleOut(targetScale = 0.88f), targetContentZIndex = -1f)
        }
    } + NavDisplay.predictivePopTransitionSpec {
        ContentTransform(fadeIn(), fadeOut() + scaleOut(targetScale = 0.88f))
    }

/**
 * Whether this page of the home pager is (at least partly) on screen. A page being
 * swiped past stays composed for a moment, so effects that should only run for the
 * page in front check it. True everywhere outside the pager.
 */
val LocalPageInView = compositionLocalOf { true }

/**
 * Whether the camera may run here: the home pager's camera page is in view or
 * was left less than [CAMERA_LINGER_MS] ago. True everywhere outside the pager.
 * Read it in small leaves ([CameraLiveEffect]): it flips as the pager swipes.
 */
val LocalCameraLive = compositionLocalOf { true }

/**
 * Runs [block] while this page is in view ([LocalPageInView]), restarting when
 * [key] changes. Only this leaf recomposes when the page comes and goes.
 */
@Composable
fun InViewEffect(key: Any?, block: suspend CoroutineScope.() -> Unit) {
    if (LocalPageInView.current) LaunchedEffect(key, block = block)
}

/**
 * Runs [block] while the camera may run ([LocalCameraLive]), restarting when a
 * key changes. Only this leaf recomposes as the pager swipes.
 */
@Composable
fun CameraLiveEffect(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) {
    if (LocalCameraLive.current) LaunchedEffect(*keys, block = block)
}

/**
 * Whether decorative motion (spinning unread cookies, streak flames, loading pulses)
 * may run here: ambient motion is on and this page is on screen. The pager keeps its
 * side pages composed, so their loops must not keep drawing frames nobody sees.
 */
val pageAmbientMotion: Boolean
    @Composable @ReadOnlyComposable
    get() = WhispTheme.ambientMotion && LocalPageInView.current
