package whisp.chat.screenshots

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import java.io.File
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.Account
import whisp.chat.core.ConversationEncryption
import whisp.chat.core.DiscordCosmetics
import whisp.chat.core.DiscordProfile
import whisp.chat.core.FailureReason
import whisp.chat.core.Friend
import whisp.chat.core.FriendActivity
import whisp.chat.core.FriendRequest
import whisp.chat.core.GroupDetails
import whisp.chat.core.GroupMember
import whisp.chat.core.GroupMemberAvatar
import whisp.chat.core.GroupSummary
import whisp.chat.core.GuildTag
import whisp.chat.core.InboxItem
import whisp.chat.core.MediaKind
import whisp.chat.core.NotificationPreferences
import whisp.chat.core.OpenedWhisp
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxStatus
import whisp.chat.core.PendingSendState
import whisp.chat.core.RegisteredDevice
import whisp.chat.core.Relationship
import whisp.chat.core.ReportReason
import whisp.chat.core.SafetyStatus
import whisp.chat.core.UserSearchResult
import whisp.chat.data.UiError
import whisp.chat.feature.auth.SignInProblem
import whisp.chat.feature.auth.SignInScreen
import whisp.chat.feature.auth.SignInUiState
import whisp.chat.feature.camera.CameraActions
import whisp.chat.feature.camera.CameraAvailability
import whisp.chat.feature.camera.CameraNotice
import whisp.chat.feature.camera.CameraScreen
import whisp.chat.feature.camera.Caption
import whisp.chat.feature.camera.Captions
import whisp.chat.feature.camera.CaptureStage
import whisp.chat.feature.camera.CapturedMedia
import whisp.chat.feature.camera.FakeViewfinder
import whisp.chat.feature.camera.FlashMode
import whisp.chat.feature.camera.Hearth
import whisp.chat.feature.camera.HearthFace
import whisp.chat.feature.camera.Lens
import whisp.chat.feature.camera.ShutterState
import whisp.chat.feature.camera.ZoomState
import whisp.chat.feature.friends.AddFriendsActions
import whisp.chat.feature.friends.AddFriendsScreen
import whisp.chat.feature.friends.AddFriendsUiState
import whisp.chat.feature.friends.FriendProfileScreen
import whisp.chat.feature.friends.FriendProfileUiState
import whisp.chat.feature.friends.FriendsActions
import whisp.chat.feature.friends.FriendsDetailContent
import whisp.chat.feature.friends.FriendsScreen
import whisp.chat.feature.friends.FriendsUiState
import whisp.chat.feature.friends.UserSearch
import whisp.chat.feature.groups.GroupScreen
import whisp.chat.feature.groups.GroupSettingsScreen
import whisp.chat.feature.groups.GroupSettingsUiState
import whisp.chat.feature.groups.GroupUiState
import whisp.chat.feature.groups.Load
import whisp.chat.feature.groups.MemberPickerScreen
import whisp.chat.feature.groups.MemberPickerUiState
import whisp.chat.feature.groups.PickerStep
import whisp.chat.feature.onboarding.OnboardingScreen
import whisp.chat.feature.onboarding.OnboardingState
import whisp.chat.feature.onboarding.PermissionStep
import whisp.chat.feature.onboarding.PolicyProblem
import whisp.chat.feature.profile.AccountScreen
import whisp.chat.feature.profile.BlockedAccountsScreen
import whisp.chat.feature.profile.BlockedUiState
import whisp.chat.feature.profile.BuildInfo
import whisp.chat.feature.profile.DeleteState
import whisp.chat.feature.profile.DevicesScreen
import whisp.chat.feature.profile.DevicesUiState
import whisp.chat.feature.profile.EncryptionRecoveryScreen
import whisp.chat.feature.profile.EncryptionResetState
import whisp.chat.feature.profile.NotificationSettingsScreen
import whisp.chat.feature.profile.NotificationsUiState
import whisp.chat.feature.profile.ProfileNavigation
import whisp.chat.feature.profile.ProfileScreen
import whisp.chat.feature.profile.ProfileStats
import whisp.chat.feature.profile.ProfileUiState
import whisp.chat.feature.safety.ReportForm
import whisp.chat.feature.safety.SafetyPrompt
import whisp.chat.feature.safety.SafetyUser
import whisp.chat.feature.send.FriendsState
import whisp.chat.feature.send.RecipientPicker
import whisp.chat.feature.send.SendRefusal
import whisp.chat.feature.send.SendSheetContent
import whisp.chat.feature.send.SendStatus
import whisp.chat.feature.send.SendTarget
import whisp.chat.feature.send.OutboxSummary
import whisp.chat.feature.send.SendingScreen
import whisp.chat.feature.send.SendingUiState
import whisp.chat.core.RecipientDelivery
import whisp.chat.core.RecipientStatus
import whisp.chat.feature.send.TermsDialog
import whisp.chat.feature.viewer.ViewerItem
import whisp.chat.feature.viewer.ViewerPosition
import whisp.chat.feature.viewer.FitOverBlur
import whisp.chat.feature.viewer.ViewerScreen
import whisp.chat.feature.viewer.ViewerUiState
import whisp.chat.migration.MigrationNotice
import whisp.chat.testing.Wallpaper
import whisp.chat.ui.app.ChromeMode
import whisp.chat.ui.app.NavigationShell
import whisp.chat.ui.app.Panes
import whisp.chat.ui.app.Route
import whisp.chat.ui.app.StartupFailedScreen
import whisp.chat.ui.app.TopLevel
import whisp.chat.ui.components.burnOut
import whisp.chat.ui.theme.WhispContrast
import whisp.chat.ui.theme.WhispDarkScope
import whisp.chat.ui.theme.WhispTheme

/**
 * JVM screenshots of the key screens with fake data. Record with
 * `./gradlew :app:recordRoborazziDebug`, compare with `verifyRoborazziDebug`.
 * PNGs land in app/src/test/screenshots.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// Robolectric needs Java 21 for SDK 36; the build uses JDK 17, so render with SDK 35.
// A plain Application keeps WhispApplication from loading the native core.
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class ScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(
        name: String,
        dark: Boolean = false,
        fontScale: Float? = null,
        /** Material You from this wallpaper; null is no dynamic color (whisp violet). */
        wallpaper: Wallpaper? = null,
        contrast: WhispContrast = WhispContrast.Standard,
        content: @Composable () -> Unit,
    ) {
        compose.setContent {
            WhispTheme(darkTheme = dark, dynamicColor = false, reduceMotion = true, contrast = contrast, accent = wallpaper?.accent) {
                if (fontScale == null) {
                    content()
                } else {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale), content = content)
                }
            }
        }
        compose.onRoot().captureRoboImage("src/test/screenshots/$name.png", ScreenshotOptions.compare)
    }

    @Test
    fun signIn() = capture("sign_in") {
        SignInScreen(SignInUiState.Idle(), onSignIn = {}, onCancel = {}, animate = false)
    }

    @Test
    fun signInDark() = capture("sign_in_dark", dark = true) {
        SignInScreen(SignInUiState.Idle(), onSignIn = {}, onCancel = {}, animate = false)
    }

    @Test
    fun signInUnavailable() = capture("sign_in_unavailable") {
        SignInScreen(
            SignInUiState.Idle(SignInProblem.Core(UiError.NotAvailableYet)),
            onSignIn = {},
            onCancel = {},
            animate = false,
        )
    }

    /** The Expo sign-in could not be carried over. */
    @Test
    fun signInMigration() = capture("sign_in_migration") {
        SignInScreen(
            SignInUiState.Idle(),
            onSignIn = {},
            onCancel = {},
            animate = false,
            notices = listOf(MigrationNotice.SignInAgain),
        )
    }

    @Test
    fun signInWaitingDark() = capture("sign_in_waiting_dark", dark = true) {
        SignInScreen(SignInUiState.WaitingForBrowser, onSignIn = {}, onCancel = {}, animate = false)
    }

    /** Font scale 2 with a notice and a problem: the content scrolls, nothing overlaps the button. */
    @Test
    fun signInLargeText() = capture("sign_in_large_text", fontScale = 2f) {
        SignInScreen(
            SignInUiState.Idle(SignInProblem.Core(UiError.NotAvailableYet)),
            onSignIn = {},
            onCancel = {},
            animate = false,
            notices = listOf(MigrationNotice.SignInAgain),
        )
    }

    @Test
    fun startupFailed() = capture("startup_failed", dark = true) {
        StartupFailedScreen(UiError.Offline, signOutError = null, onSignOut = {}, onRetry = {})
    }

    /** A friends refresh that failed over a list already shown: title, cause, Try again. */
    @Test
    fun friendsRefreshProblem() = capture("friends_refresh_problem") {
        FriendsScreen(FriendsList.copy(error = UiError.Offline), Account, SnackbarHostState(), FriendsActions(), now = Now)
    }

    @Test
    fun camera() = capture("camera") {
        CameraScreen(
            stage = CaptureStage.Viewfinder,
            account = Account,
            target = null,
            hearth = HearthSample,
            lens = Lens.Back,
            flash = FlashMode.Auto,
            availability = CameraAvailability.Ready,
            shutter = ShutterState.Idle,
            snackbarHostState = SnackbarHostState(),
            actions = CameraActions(),
            viewfinder = { FakeViewfinder() },
            zoom = ZoomState(1f, 0.5f, 10f),
        )
    }

    /** In the shell: the bar floats transparent over the viewfinder, aimed at maya. */
    @Test
    fun cameraShellTarget() = cameraShellTarget("camera_shell_target", wallpaper = null)

    // The camera under Material You: the Friends badge and the aimed ring take the signal.
    @Test fun cameraBlue() = cameraShellTarget("camera_blue", Wallpaper.Blue)
    @Test fun cameraGreen() = cameraShellTarget("camera_green", Wallpaper.Green)
    @Test fun cameraPink() = cameraShellTarget("camera_pink", Wallpaper.Pink)

    private fun cameraShellTarget(name: String, wallpaper: Wallpaper?) = capture(name, wallpaper = wallpaper) {
        Shell(TopLevel.Camera, unread = 3, chrome = ChromeMode.Floating) {
            CameraScreen(
                stage = CaptureStage.Viewfinder,
                account = Account,
                target = SendTarget.Friend("u10", "maya"),
                hearth = HearthSample,
                lens = Lens.Back,
                flash = FlashMode.Off,
                availability = CameraAvailability.Ready,
                shutter = ShutterState.Idle,
                snackbarHostState = SnackbarHostState(),
                actions = CameraActions(),
                viewfinder = { FakeViewfinder() },
                zoom = ZoomState(1f, 0.5f, 10f),
            )
        }
    }

    @Test
    fun cameraRecording() = capture("camera_recording") {
        CameraScreen(
            stage = CaptureStage.Viewfinder,
            account = Account,
            target = SendTarget.Friend("u1", "Avery"),
            hearth = Hearth(),
            lens = Lens.Back,
            flash = FlashMode.Off,
            availability = CameraAvailability.Ready,
            shutter = ShutterState.Recording(0.35f),
            snackbarHostState = SnackbarHostState(),
            actions = CameraActions(),
            viewfinder = { FakeViewfinder() },
            zoom = ZoomState(1f, 0.5f, 10f),
        )
    }

    @Test
    fun cameraReview() = capture("camera_review") {
        CameraScreen(
            stage = CaptureStage.Review(
                PreviewMedia,
                Captions(listOf(Caption(1, "first try at the bouldering gym", 0.7f), Caption(2, "day 12", 0.18f))),
                RecipientPicker(FriendsState.Loaded(Friends, Groups)),
            ),
            account = Account,
            target = null,
            hearth = Hearth(),
            lens = Lens.Back,
            flash = FlashMode.Off,
            availability = CameraAvailability.Ready,
            shutter = ShutterState.Idle,
            snackbarHostState = SnackbarHostState(),
            actions = CameraActions(),
            viewfinder = { FakeViewfinder() },
            reviewMedia = { FakeViewfinder() },
        )
    }

    /** A camera notice a second in (its clock held, so it is still up). */
    private fun cameraNotice(name: String, stage: CaptureStage, notice: CameraNotice) {
        val snackbar = SnackbarHostState()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            WhispTheme(darkTheme = false, dynamicColor = false, reduceMotion = true) {
                androidx.compose.runtime.LaunchedEffect(Unit) { snackbar.showSnackbar(notice) }
                CameraScreen(
                    stage = stage,
                    account = Account,
                    target = null,
                    hearth = HearthSample,
                    lens = Lens.Back,
                    flash = FlashMode.Auto,
                    availability = CameraAvailability.Ready,
                    shutter = ShutterState.Idle,
                    snackbarHostState = snackbar,
                    actions = CameraActions(),
                    viewfinder = { FakeViewfinder() },
                    reviewMedia = { FakeViewfinder() },
                )
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onRoot().captureRoboImage("src/test/screenshots/$name.png", ScreenshotOptions.compare)
    }

    /** Spec 13.2: a send's notice takes the hearth pill's place, top leading; never by the shutter. */
    @Test
    fun cameraSendNotice() = cameraNotice(
        "camera_send_notice",
        CaptureStage.Viewfinder,
        CameraNotice("Sending to theo", CameraNotice.Tone.Sending),
    )

    /** In review a notice drops in at the top center. */
    @Test
    fun reviewNotice() = cameraNotice(
        "review_notice",
        CaptureStage.Review(PreviewMedia, Captions(), RecipientPicker(FriendsState.Loaded(Friends, Groups))),
        CameraNotice("Saved to Photos", CameraNotice.Tone.Done),
    )

    /** Review aimed at maya: the ember FAB names her; the toolbar is neutral dark. */
    @Test
    fun reviewTarget() = capture("review_target") {
        CameraScreen(
            stage = CaptureStage.Review(PreviewMedia, Captions(), RecipientPicker(FriendsState.Loaded(Friends, Groups))),
            account = Account,
            target = SendTarget.Friend("u10", "maya"),
            hearth = Hearth(),
            lens = Lens.Back,
            flash = FlashMode.Off,
            availability = CameraAvailability.Ready,
            shutter = ShutterState.Idle,
            snackbarHostState = SnackbarHostState(),
            actions = CameraActions(),
            viewfinder = { FakeViewfinder() },
            reviewMedia = { FakeViewfinder() },
            saved = true,
        )
    }

    /** Review aimed at a group whose name needs a second line: the button shows all of it. */
    @Test
    fun reviewTargetGroup() = capture("review_target_group") {
        CameraScreen(
            stage = CaptureStage.Review(PreviewMedia, Captions(), RecipientPicker(FriendsState.Loaded(Friends, Groups))),
            account = Account,
            target = SendTarget.Group("g1", "climbing crew"),
            hearth = Hearth(),
            lens = Lens.Back,
            flash = FlashMode.Off,
            availability = CameraAvailability.Ready,
            shutter = ShutterState.Idle,
            snackbarHostState = SnackbarHostState(),
            actions = CameraActions(),
            viewfinder = { FakeViewfinder() },
            reviewMedia = { FakeViewfinder() },
        )
    }

    /** Addressed review, Send pressed: the button itself queues (no sheet) and shows it working. */
    @Test
    fun reviewTargetSending() = capture("review_target_sending") {
        CameraScreen(
            stage = CaptureStage.Review(
                PreviewMedia,
                Captions(),
                RecipientPicker(FriendsState.Loaded(Friends, Groups), selectedIds = listOf("u1"), send = SendStatus.Enqueueing),
            ),
            account = Account,
            target = SendTarget.Friend("u1", "Avery"),
            hearth = Hearth(),
            lens = Lens.Back,
            flash = FlashMode.Off,
            availability = CameraAvailability.Ready,
            shutter = ShutterState.Idle,
            snackbarHostState = SnackbarHostState(),
            actions = CameraActions(),
            viewfinder = { FakeViewfinder() },
            reviewMedia = { FakeViewfinder() },
        )
    }

    @Test
    fun sendSheetRecent() = capture("send_sheet_recent") {
        SendSheet(RecipientPicker(FriendsState.Loaded(Friends, Groups), selectedIds = listOf("u1")))
    }

    @Test
    fun sendSheetEmpty() = capture("send_sheet_empty") {
        SendSheet(RecipientPicker(FriendsState.Loaded(emptyList())))
    }

    @Test
    fun sendSheetSending() = capture("send_sheet_sending") {
        SendSheet(RecipientPicker(FriendsState.Loaded(Friends, Groups), selectedIds = listOf("u4", "u1"), send = SendStatus.Enqueueing))
    }

    @Test
    fun sendSheetSent() = capture("send_sheet_sent") {
        SendSheet(RecipientPicker(FriendsState.Loaded(Friends, Groups), selectedIds = listOf("u4")), sent = true)
    }

    @Test
    fun sendSheet() = capture("send_sheet") {
        SendSheet(RecipientPicker(FriendsState.Loaded(Friends, Groups), selectedIds = listOf("u4", "u1")))
    }

    @Test
    fun sendSheetGroup() = capture("send_sheet_group") {
        SendSheet(RecipientPicker(FriendsState.Loaded(Friends, Groups), selectedGroupId = "g1"))
    }

    @Test
    fun sendSheetDark() = capture("send_sheet_dark", dark = true) {
        SendSheet(
            RecipientPicker(
                FriendsState.Loaded(Friends),
                selectedIds = listOf("u2"),
                send = SendStatus.Refused(SendRefusal.Suspended),
            ),
        )
    }

    @Test
    fun termsDialog() = capture("terms_dialog") {
        Surface(Modifier.fillMaxSize()) {
            TermsDialog(SendStatus.TermsRequired(), onAccept = {}, onDismiss = {})
        }
    }

    @Test
    fun friends() = capture("friends") {
        FriendsScreen(FriendsList, Account, SnackbarHostState(), FriendsActions(), now = Now)
    }

    /** The account's Expo identity could not be carried over, and the import must restart. */
    @Test
    fun friendsMigration() = capture("friends_migration") {
        FriendsScreen(
            FriendsList, Account, SnackbarHostState(), FriendsActions(), now = Now,
            notices = listOf(MigrationNotice.OlderWhispsLocked(Account.id), MigrationNotice.RestartToFinish),
        )
    }

    @Test
    fun friendsMigrationDark() = capture("friends_migration_dark", dark = true) {
        FriendsScreen(
            FriendsList, Account, SnackbarHostState(), FriendsActions(), now = Now,
            notices = listOf(MigrationNotice.OlderWhispsLocked(Account.id)),
        )
    }

    @Test
    fun friendsDark() = capture("friends_dark", dark = true) {
        FriendsScreen(FriendsList, Account, SnackbarHostState(), FriendsActions(), now = Now)
    }

    /** Partial delivery and paused sends: "needs update" and "Send paused · Tap to retry" rows. */
    @Test
    fun friendsDelivery() = capture("friends_delivery") {
        FriendsScreen(
            FriendsUiState(
                friends = listOf(
                    Friend(
                        "u3", "Sam", null, 0u,
                        activity = FriendActivity.SendFailed(MediaKind.PHOTO, FailureReason.RECIPIENT_UPDATE_REQUIRED),
                    ),
                    Friend("u7", "Casey", null, 4u, activity = FriendActivity.Sending(MediaKind.PHOTO, PendingSendState.BLOCKED)),
                    Friend("u1", "Avery", null, 12u, activity = FriendActivity.Sent(MediaKind.PHOTO, Now.minusSeconds(60), opened = false)),
                ),
                outbox = listOf(
                    OutboxItem("j3", MediaKind.PHOTO, listOf("u7"), Now, OutboxStatus.Blocked("offline", FailureReason.OFFLINE)),
                ),
                loading = false,
            ),
            Account, SnackbarHostState(), FriendsActions(), now = Now,
        )
    }

    @Test
    fun sendSheetNeedsUpdate() = capture("send_sheet_needs_update") {
        SendSheet(
            RecipientPicker(
                FriendsState.Loaded(Friends.filter { it.id in setOf("u6", "u1", "u2") }.sortedBy { it.id != "u6" }),
                selectedIds = listOf("u1"),
            ),
        )
    }

    @Test
    fun friendsEmpty() = capture("friends_empty") {
        FriendsScreen(FriendsUiState(loading = false), Account, SnackbarHostState(), FriendsActions(), now = Now)
    }

    /** Three people waiting: the New rail, the hearth at its warmest, the shell's badge. */
    @Test
    fun friendsRail() = capture("friends_rail") {
        Shell(TopLevel.Friends, unread = RailState.totalUnread) {
            FriendsScreen(RailState, Account, SnackbarHostState(), FriendsActions(), now = Now)
        }
    }

    @Test
    fun friendsRailDark() = capture("friends_rail_dark", dark = true) {
        Shell(TopLevel.Friends, unread = RailState.totalUnread) {
            FriendsScreen(RailState, Account, SnackbarHostState(), FriendsActions(), now = Now)
        }
    }

    // Material You: the signal takes each wallpaper's accent hue; surfaces and actions stay whisp's.
    @Test fun friendsRailBlue() = wallpaperRail(Wallpaper.Blue, dark = false)
    @Test fun friendsRailBlueDark() = wallpaperRail(Wallpaper.Blue, dark = true)
    @Test fun friendsRailGreen() = wallpaperRail(Wallpaper.Green, dark = false)
    @Test fun friendsRailGreenDark() = wallpaperRail(Wallpaper.Green, dark = true)
    @Test fun friendsRailPink() = wallpaperRail(Wallpaper.Pink, dark = false)
    @Test fun friendsRailPinkDark() = wallpaperRail(Wallpaper.Pink, dark = true)
    @Test fun sendSheetBlue() = wallpaperSendSheet(Wallpaper.Blue)
    @Test fun sendSheetGreen() = wallpaperSendSheet(Wallpaper.Green)
    @Test fun sendSheetPink() = wallpaperSendSheet(Wallpaper.Pink)
    @Test fun signInBlue() = wallpaperSignIn(Wallpaper.Blue)
    @Test fun signInGreen() = wallpaperSignIn(Wallpaper.Green)
    @Test fun signInPink() = wallpaperSignIn(Wallpaper.Pink)

    private fun wallpaperRail(wallpaper: Wallpaper, dark: Boolean) {
        val name = "friends_rail_${if (dark) "dark_" else ""}${wallpaper.name.lowercase()}"
        capture(name, dark = dark, wallpaper = wallpaper) {
            Shell(TopLevel.Friends, unread = RailState.totalUnread) {
                FriendsScreen(RailState, Account, SnackbarHostState(), FriendsActions(), now = Now)
            }
        }
    }

    private fun wallpaperSendSheet(wallpaper: Wallpaper) =
        capture("send_sheet_${wallpaper.name.lowercase()}", wallpaper = wallpaper) {
            SendSheet(RecipientPicker(FriendsState.Loaded(Friends, Groups), selectedIds = listOf("u4", "u1")))
        }

    private fun wallpaperSignIn(wallpaper: Wallpaper) =
        capture("sign_in_${wallpaper.name.lowercase()}", wallpaper = wallpaper) {
            SignInScreen(SignInUiState.Idle(), onSignIn = {}, onCancel = {}, animate = false)
        }

    @Test
    fun friendsHighContrast() = capture("friends_high_contrast", contrast = WhispContrast.High) {
        FriendsScreen(FriendsList, Account, SnackbarHostState(), FriendsActions(), now = Now)
    }

    /** The one add action, open: both choices named, the request count on Add friends. */
    @Test
    fun friendsAddMenu() {
        compose.setContent {
            WhispTheme(darkTheme = false, dynamicColor = false, reduceMotion = true, contrast = WhispContrast.Standard) {
                FriendsScreen(RailState, Account, SnackbarHostState(), FriendsActions(), now = Now)
            }
        }
        compose.onNodeWithContentDescription("Add, 2 friend requests").performClick()
        compose.waitForIdle()
        captureScreenRoboImage("src/test/screenshots/friends_add_menu.png", ScreenshotOptions.compare)
    }

    /** Medium/expanded widths: a collapsed wide rail, and the list capped at a readable width. */
    @Test
    @Config(qualifiers = "w900dp-h640dp-xhdpi")
    fun friendsRail_wide() = capture("friends_rail_wide") {
        Shell(TopLevel.Friends, unread = RailState.totalUnread) {
            FriendsScreen(RailState, Account, SnackbarHostState(), FriendsActions(), now = Now)
        }
    }

    /** Every row status in the grammar, with nothing unread: no rail, a faint hearth. */
    @Test
    @Config(qualifiers = "w411dp-h1500dp-xxhdpi")
    fun friendsStatuses() = capture("friends_statuses") {
        FriendsScreen(
            FriendsUiState(friends = StatusFriends, loading = false),
            Account, SnackbarHostState(), FriendsActions(), now = Now,
        )
    }

    @Test
    @Config(qualifiers = "w411dp-h1500dp-xxhdpi")
    fun friendsStatusesDark() = capture("friends_statuses_dark", dark = true) {
        FriendsScreen(
            FriendsUiState(friends = StatusFriends, loading = false),
            Account, SnackbarHostState(), FriendsActions(), now = Now,
        )
    }

    /** Font scale 2: the rail becomes full-width rows and rows grow. */
    @Test
    fun friendsLargeText() = capture("friends_large_text", fontScale = 2f) {
        FriendsScreen(RailState, Account, SnackbarHostState(), FriendsActions(), now = Now)
    }

    @Test
    fun friendsSearchEmpty() = capture("friends_search_empty") {
        FriendsScreen(FriendsList.copy(query = "zed"), Account, SnackbarHostState(), FriendsActions(), now = Now)
    }

    @Test
    fun friendsLoading() = capture("friends_loading") {
        FriendsScreen(FriendsUiState(), Account, SnackbarHostState(), FriendsActions(), now = Now)
    }

    @Test
    fun friendsEmptyDark() = capture("friends_empty_dark", dark = true) {
        Shell(TopLevel.Friends) {
            FriendsScreen(FriendsUiState(loading = false), Account, SnackbarHostState(), FriendsActions(), now = Now)
        }
    }

    @Test
    fun viewer() = capture("viewer") {
        ViewerScreen(
            state = ViewerUiState.Showing(OpenedWhisp("d1", "m1", "u1", MediaKind.PHOTO, "/whisp.jpg"), ViewerPosition(1, 3)),
            items = ViewerItems,
            onDrawn = {},
            onDisplayed = {},
            onNext = {},
            onClose = {},
            onRetry = {},
            now = Now,
            image = { _, _, displayed -> Shown(displayed) { FakeViewfinder() } },
        )
    }

    /** Wide windows fit the portrait photo whole over a blurred copy of itself. */
    @Test
    @Config(qualifiers = "w900dp-h640dp-xhdpi")
    fun viewerWide() = capture("viewer_wide") {
        ViewerScreen(
            state = ViewerUiState.Showing(OpenedWhisp("d1", "m1", "u1", MediaKind.PHOTO, "/whisp.jpg"), ViewerPosition(1, 3)),
            items = ViewerItems,
            onDrawn = {},
            onDisplayed = {},
            onNext = {},
            onClose = {},
            onRetry = {},
            now = Now,
            image = { _, _, displayed ->
                Shown(displayed) {
                    FitOverBlur { scale, modifier, _ -> androidx.compose.foundation.Image(PortraitPhoto, null, contentScale = scale, modifier = modifier) }
                }
            },
        )
    }

    /** The burn shader (API 33+ path) a quarter, half and three quarters through. */
    @Test
    fun burn25() = capture("burn_25") { BurnFrame(0.25f) { FakeViewfinder() } }

    @Test
    fun burn50() = capture("burn_50") { BurnFrame(0.5f) { FakeViewfinder() } }

    @Test
    fun burn75() = capture("burn_75") { BurnFrame(0.75f) { FakeViewfinder() } }

    /**
     * The same frames over a real photo, for design review beside iOS: written to
     * build/burn-frames, never compared. Runs only where the demo photo exists.
     */
    @Test
    fun burnPhotoFrames() {
        val photo = java.io.File("/tmp/whisp-design/media/photo-1.jpg")
        org.junit.Assume.assumeTrue("no demo photo at $photo", photo.exists())
        val bitmap = android.graphics.BitmapFactory.decodeFile(photo.path).asImageBitmap()
        var progress by mutableStateOf(0.25f)
        compose.setContent {
            WhispTheme(darkTheme = true, dynamicColor = false, reduceMotion = true) {
                BurnFrame(progress) {
                    androidx.compose.foundation.Image(bitmap, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                }
            }
        }
        val out = java.io.File("build/burn-frames").apply { mkdirs() }
        for (percent in listOf(25, 50, 75)) {
            progress = percent / 100f
            compose.waitForIdle()
            val image = compose.onRoot().captureToImage().asAndroidBitmap()
            java.io.FileOutputStream(java.io.File(out, "burn-$percent.png")).use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** Burnt areas are transparent: the viewer's warm ink backdrop shows through. */
    @Composable
    private fun BurnFrame(progress: Float, content: @Composable () -> Unit) {
        val backdrop = androidx.compose.ui.graphics.Brush.radialGradient(
            listOf(androidx.compose.ui.graphics.Color(0xFF541F0D), androidx.compose.ui.graphics.Color(0xFF0B0B0E)),
        )
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(backdrop)) {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().burnOut({ progress })) { content() }
        }
    }

    /**
     * Motion frames with animations on: [frame] taps through the viewer, then holds
     * the clock [afterMs] into what the tap started.
     */
    private fun viewerFrame(name: String, from: ViewerUiState, to: ViewerUiState, afterMs: Long, beneath: @Composable () -> Unit = {}) {
        compose.mainClock.autoAdvance = false
        var state by mutableStateOf(from)
        compose.setContent {
            WhispTheme(darkTheme = true, dynamicColor = false, reduceMotion = false) {
                Box(Modifier.fillMaxSize()) {
                    beneath()
                    ViewerScreen(
                        state = state,
                        items = ViewerItems,
                        onDrawn = {},
                        onDisplayed = {},
                        onNext = { state = to },
                        onClose = {},
                        onRetry = {},
                        now = Now,
                        image = { file, _, displayed -> Shown(displayed) { if (file.path == "/d1.jpg") FakeViewfinder() else NextPhoto() } },
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onRoot().performClick()
        compose.mainClock.advanceTimeBy(afterMs)
        compose.onRoot().captureRoboImage("src/test/screenshots/$name.png", ScreenshotOptions.compare)
    }

    /** Fake media that reports itself drawn, as the real image and video do. */
    @Composable
    private fun Shown(displayed: () -> Unit, content: @Composable () -> Unit) {
        content()
        androidx.compose.runtime.LaunchedEffect(Unit) { displayed() }
    }

    @Composable
    private fun NextPhoto() {
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.linearGradient(listOf(Color(0xFF0E2A47), Color(0xFF2F7F8F), Color(0xFFBFE3D0)))),
        )
    }

    /** Tapping to the next whisp: it is already beneath while the old photo burns. */
    @Test
    fun viewerAdvanceBurnMid() = viewerFrame(
        "viewer_advance_burn_mid",
        from = ViewerUiState.Showing(OpenedWhisp("d1", "m1", "u1", MediaKind.PHOTO, "/d1.jpg"), ViewerPosition(0, 2)),
        to = ViewerUiState.Showing(OpenedWhisp("d2", "m2", "u1", MediaKind.PHOTO, "/d2.jpg"), ViewerPosition(1, 2)),
        afterMs = 320,
    )

    /** Tapping ahead of the next whisp's decryption: its sender's face waits beneath the burn. */
    @Test
    fun viewerAdvanceOpeningBurnMid() = viewerFrame(
        "viewer_advance_opening_burn_mid",
        from = ViewerUiState.Showing(OpenedWhisp("d1", "m1", "u1", MediaKind.PHOTO, "/d1.jpg"), ViewerPosition(0, 2)),
        to = ViewerUiState.Opening(ViewerPosition(1, 2)),
        afterMs = 500,
    )

    /** Tapping past the last whisp: it burns over Friends, never over an empty backdrop. */
    @Test
    fun viewerLastBurnMid() = viewerFrame(
        "viewer_last_burn_mid",
        from = ViewerUiState.Showing(OpenedWhisp("d1", "m1", "u1", MediaKind.PHOTO, "/d1.jpg"), ViewerPosition(0, 1)),
        to = ViewerUiState.Closed,
        afterMs = 320,
        beneath = { FriendsScreen(FriendsList, Account, SnackbarHostState(), FriendsActions(), now = Now) },
    )

    @Test
    fun viewerOpening() = capture("viewer_opening") {
        ViewerScreen(
            state = ViewerUiState.Opening(ViewerPosition(0, 3)),
            items = ViewerItems,
            onDrawn = {},
            onDisplayed = {},
            onNext = {},
            onClose = {},
            onRetry = {},
            now = Now,
        )
    }

    @Test
    fun viewerGroup() = capture("viewer_group") {
        ViewerScreen(
            state = ViewerUiState.Showing(OpenedWhisp("d1", "m1", "u1", MediaKind.PHOTO, "/whisp.jpg", groupId = "g1"), ViewerPosition(0, 2)),
            items = listOf(
                ViewerItem("d1", "u1", "Avery", SendTarget.Group("g1", "climbing crew"), receivedAtMillis = Now.minusSeconds(60).toEpochMilli()),
                ViewerItem("d2", "u4", "Riley", SendTarget.Group("g1", "climbing crew"), receivedAtMillis = Now.toEpochMilli()),
            ),
            onDrawn = {},
            onDisplayed = {},
            onNext = {},
            onClose = {},
            onRetry = {},
            now = Now,
            image = { _, _, displayed -> Shown(displayed) { FakeViewfinder() } },
        )
    }

    @Test
    fun viewerVideo() = capture("viewer_video") {
        ViewerScreen(
            state = ViewerUiState.Showing(
                OpenedWhisp("d1", "m1", "u1", MediaKind.VIDEO, "/whisp.mp4", durationMs = 8_000uL),
                ViewerPosition(0, 1),
            ),
            items = listOf(ViewerItem("d1", "u4", "Riley", SendTarget.Friend("u4", "Riley"), receivedAtMillis = Now.minusSeconds(300).toEpochMilli())),
            onDrawn = {},
            onDisplayed = {},
            onNext = {},
            onClose = {},
            onRetry = {},
            now = Now,
            video = { _, _, displayed, progress -> Shown(displayed) { FakeViewfinder() }; progress(0.4f) },
        )
    }

    @Test
    fun viewerFailed() = capture("viewer_failed") {
        ViewerScreen(
            ViewerUiState.Failed(UiError.Offline, ViewerPosition(0, 2)),
            items = ViewerItems,
            onDrawn = {},
            onDisplayed = {},
            onNext = {},
            onClose = {},
            onRetry = {},
            now = Now,
        )
    }

    @Test
    fun viewerAlreadyViewed() = capture("viewer_already_viewed") {
        ViewerScreen(
            ViewerUiState.Failed(UiError.Failure(FailureReason.ALREADY_VIEWED), ViewerPosition(0, 1)),
            items = ViewerItems,
            onDrawn = {},
            onDisplayed = {},
            onNext = {},
            onClose = {},
            onRetry = {},
            now = Now,
        )
    }

    @Test
    fun addFriends() = capture("add_friends") {
        AddFriendsScreen(
            AddFriendsUiState(
                query = "bea",
                search = UserSearch.Results(
                    "bea",
                    listOf(
                        UserSearchResult("u7", "bea", null, Relationship.NONE),
                        UserSearchResult("u8", "beatrix", null, Relationship.REQUEST_PENDING),
                        UserSearchResult("u9", "beau", null, Relationship.FRIEND),
                    ),
                ),
                requests = listOf(FriendRequest("r1", "u9", "Zoe"), FriendRequest("r2", "u10", "Yan")),
            ),
            SnackbarHostState(),
            AddFriendsActions(),
        )
    }

    @Test
    fun addFriendsSearching() = capture("add_friends_searching") {
        AddFriendsScreen(
            AddFriendsUiState(query = "bea", search = UserSearch.Searching("bea"), requests = listOf(FriendRequest("r1", "u9", "Zoe"))),
            SnackbarHostState(),
            AddFriendsActions(),
        )
    }

    @Test
    fun addFriendsDarkLargeText() = capture("add_friends_dark_large_text", dark = true, fontScale = 2f) {
        AddFriendsScreen(
            AddFriendsUiState(requests = listOf(FriendRequest("r1", "u9", "Zoe"))),
            SnackbarHostState(),
            AddFriendsActions(),
            username = "augie",
        )
    }

    /** Nothing typed and nobody asking: the invitation with your shareable @username fills the page. */
    @Test
    fun addFriendsIdle() = capture("add_friends_idle") {
        AddFriendsScreen(AddFriendsUiState(), SnackbarHostState(), AddFriendsActions(), username = "augie")
    }

    @Test
    fun addFriendsRequestsDark() = capture("add_friends_requests_dark", dark = true) {
        AddFriendsScreen(
            AddFriendsUiState(requests = listOf(FriendRequest("r1", "u9", "Zoe"), FriendRequest("r2", "u10", "Yan"))),
            SnackbarHostState(),
            AddFriendsActions(),
            username = "augie",
        )
    }

    @Test
    fun addFriendsNoResults() = capture("add_friends_no_results") {
        AddFriendsScreen(
            AddFriendsUiState(query = "mayaa", search = UserSearch.Results("mayaa", emptyList())),
            SnackbarHostState(),
            AddFriendsActions(),
        )
    }

    @Test
    fun groupNothingNewDark() = capture("group_nothing_new_dark", dark = true) {
        Shell(TopLevel.Friends) {
            GroupScreen(
                state = GroupUiState(details = Load.Loaded(GroupDetailsSample)),
                initialName = "climbing crew",
                myId = "me",
                onBack = {}, onRefresh = {}, onOpen = {}, onSend = {}, onSettings = {},
                now = Now,
            )
        }
    }

    @Test
    fun groupSettingsDark() = capture("group_settings_dark", dark = true) {
        GroupSettingsScreen(
            GroupSettingsUiState(
                details = Load.Loaded(GroupDetailsSample),
                name = "climbing crew at dawn",
                encryption = ConversationEncryption.PostQuantum,
            ),
            myId = "me",
            snackbarHostState = SnackbarHostState(),
            onBack = {}, onNameChange = {}, onRename = {}, onAddMembers = {}, onLeave = {}, onRetry = {},
        )
    }

    /** No friends yet: nothing to pick, so the one way forward is Add friends. */
    @Test
    fun createGroupEmptyDark() = capture("create_group_empty_dark", dark = true) {
        MemberPickerScreen(
            MemberPickerUiState(friends = Load.Loaded(emptyList())),
            creating = true,
            canSubmit = false,
            onBack = {}, onName = {}, onQuery = {}, onToggle = {}, onSubmit = {}, onRetry = {},
        )
    }

    @Test
    fun onboardingNotificationsDark() = capture("onboarding_notifications_dark", dark = true) {
        OnboardingScreen(OnboardingState.Permission(PermissionStep.Notifications, 2, 3), {}, {}, {}, {}, {})
    }

    /** Expanded width: Friends and the group it opened, side by side. */
    @Test
    @Config(qualifiers = "w900dp-h640dp-xhdpi")
    fun friendsGroupListDetailWide() = capture("friends_group_list_detail_wide") {
        val listDetail = rememberListDetailSceneStrategy<NavKey>()
        Shell(TopLevel.Friends, unread = RailState.totalUnread) {
            NavDisplay(
                backStack = listOf<NavKey>(Route.Friends, Route.Group("g1", "climbing crew")),
                sceneStrategies = listOf(listDetail),
                onBack = {},
                entryProvider = entryProvider {
                    entry<Route.Friends>(metadata = Panes.friendsList { FriendsDetailContent(RailState, {}, {}) }) {
                        FriendsScreen(RailState, Account, SnackbarHostState(), FriendsActions(), now = Now)
                    }
                    entry<Route.Group>(metadata = Panes.friendsDetail) {
                        GroupScreen(
                            state = GroupUiState(
                                details = Load.Loaded(GroupDetailsSample),
                                unread = listOf(InboxItem("d1", "m1", "u1", null, Now.minusSeconds(600), MediaKind.PHOTO, "g1")),
                            ),
                            initialName = "climbing crew",
                            myId = "me",
                            onBack = {}, onRefresh = {}, onOpen = {}, onSend = {}, onSettings = {},
                            now = Now,
                        )
                    }
                },
            )
        }
    }

    /** Expanded width, nothing opened yet: what is waiting, beside the list. */
    @Test
    @Config(qualifiers = "w900dp-h640dp-xhdpi")
    fun friendsDetailWaitingWide() = capture("friends_detail_waiting_wide") {
        val listDetail = rememberListDetailSceneStrategy<NavKey>()
        Shell(TopLevel.Friends, unread = RailState.totalUnread) {
            NavDisplay(
                backStack = listOf<NavKey>(Route.Friends),
                sceneStrategies = listOf(listDetail),
                onBack = {},
                entryProvider = entryProvider {
                    entry<Route.Friends>(metadata = Panes.friendsList { FriendsDetailContent(RailState, {}, {}) }) {
                        FriendsScreen(RailState, Account, SnackbarHostState(), FriendsActions(), now = Now)
                    }
                },
            )
        }
    }

    @Test
    @Config(qualifiers = "w900dp-h640dp-xhdpi")
    fun friendsDetailCaughtUpWide() = capture("friends_detail_caught_up_wide") {
        FriendsDetailContent(FriendsList.copy(inbox = emptyList(), groups = emptyList(), friends = emptyList()), {}, {})
    }

    @Test
    fun group() = capture("group") {
        GroupScreen(
            state = GroupUiState(
                details = Load.Loaded(GroupDetailsSample),
                unread = listOf(
                    InboxItem("d1", "m1", "u1", null, Now.minusSeconds(600), MediaKind.PHOTO, "g1"),
                    InboxItem("d2", "m2", "u1", null, Now.minusSeconds(300), MediaKind.PHOTO, "g1"),
                    InboxItem("d3", "m3", "u4", null, Now.minusSeconds(60), MediaKind.VIDEO, "g1"),
                ),
            ),
            initialName = "climbing crew",
            myId = "me",
            onBack = {}, onRefresh = {}, onOpen = {}, onSend = {}, onSettings = {},
            now = Now,
        )
    }

    @Test
    fun groupSettings() = capture("group_settings") {
        GroupSettingsScreen(
            GroupSettingsUiState(
                details = Load.Loaded(GroupDetailsSample),
                name = "climbing crew",
                encryption = ConversationEncryption.Downgraded(listOf("u2")),
            ),
            myId = "me",
            snackbarHostState = SnackbarHostState(),
            onBack = {}, onNameChange = {}, onRename = {}, onAddMembers = {}, onLeave = {}, onRetry = {},
        )
    }

    @Test
    fun createGroup() = capture("create_group") {
        MemberPickerScreen(
            MemberPickerUiState(friends = Load.Loaded(Friends), selected = listOf("u1", "u2")),
            creating = true,
            canSubmit = false,
            onBack = {}, onName = {}, onQuery = {}, onToggle = {}, onSubmit = {}, onRetry = {},
        )
    }

    @Test
    fun createGroupName() = capture("create_group_name") {
        MemberPickerScreen(
            MemberPickerUiState(friends = Load.Loaded(Friends), selected = listOf("u1", "u2"), name = "weekend", step = PickerStep.Name),
            creating = true,
            canSubmit = true,
            onBack = {}, onName = {}, onQuery = {}, onToggle = {}, onSubmit = {}, onRetry = {},
        )
    }

    @Test
    fun groupAddMembers() = capture("group_add_members") {
        MemberPickerScreen(
            MemberPickerUiState(friends = Load.Loaded(Friends), existing = setOf("u1", "u2", "u4"), selected = listOf("u5"), groupName = "climbing crew"),
            creating = false,
            canSubmit = true,
            onBack = {}, onName = {}, onQuery = {}, onToggle = {}, onSubmit = {}, onRetry = {},
        )
    }

    @Test
    fun groupAddMembersEveryone() = capture("group_add_members_everyone") {
        MemberPickerScreen(
            MemberPickerUiState(friends = Load.Loaded(Friends), existing = Friends.map { it.id }.toSet(), groupName = "climbing crew"),
            creating = false,
            canSubmit = false,
            onBack = {}, onName = {}, onQuery = {}, onToggle = {}, onSubmit = {}, onRetry = {},
        )
    }

    private val profileNavigation = ProfileNavigation({}, {}, {}, {}, {})

    @Test
    fun profile() = capture("profile") {
        ProfileScreen(
            state = ProfileUiState(
                profile = Load.Loaded(
                    DiscordProfile(
                        "Augie", "augie", null,
                        DiscordCosmetics(
                            bannerUrl = null,
                            accentColor = 0x3A2F6Bu,
                            avatarDecorationUrl = null,
                            guildTag = GuildTag("WSP", null),
                            nameplateUrl = null,
                            badges = listOf("Active Developer", "HypeSquad Balance", "Early Nitro Supporter", "Verified Bot"),
                            lastSyncedAt = Now,
                        ),
                        needsRefresh = false,
                    ),
                ),
                safety = SafetyStatus.AcceptanceRequired("2026-09-21.1"),
            ),
            account = Account,
            build = Build,
            snackbarHostState = SnackbarHostState(),
            navigation = profileNavigation,
            onRefresh = {}, onAcceptTerms = {}, onSignOut = {}, onOpenUrl = {},
        )
    }

    @Test
    fun profileDark() = capture("profile_dark", dark = true) {
        ProfileScreen(
            state = ProfileUiState(
                profile = Load.Loaded(DiscordProfile("Augie", "augie", null, null, false)),
                safety = SafetyStatus.Allowed,
                stats = ProfileStats(friends = 12, groups = 3, bestStreak = 41),
                outbox = OutboxSummary(sending = 2, paused = 1, failed = 0),
            ),
            account = Account,
            build = Build,
            snackbarHostState = SnackbarHostState(),
            navigation = profileNavigation,
            onRefresh = {}, onAcceptTerms = {}, onSignOut = {}, onOpenUrl = {},
        )
    }

    @Test
    fun sending() = capture("sending") {
        SendingScreen(
            SendingUiState(
                items = listOf(
                    OutboxItem("j1", MediaKind.PHOTO, listOf("u2", "u4"), Now.minusSeconds(20), OutboxStatus.Sending(null)),
                    OutboxItem("j2", MediaKind.PHOTO, listOf("u7"), Now.minusSeconds(3_600), OutboxStatus.Blocked("offline", FailureReason.OFFLINE)),
                    OutboxItem(
                        "j3", MediaKind.PHOTO, listOf("u1", "u6"), Now.minusSeconds(5_400), OutboxStatus.Sent,
                        recipients = listOf(RecipientDelivery("u1", RecipientStatus.DELIVERED), RecipientDelivery("u6", RecipientStatus.SKIPPED)),
                    ),
                    OutboxItem("j4", MediaKind.VIDEO, emptyList(), Now.minusSeconds(7_200), OutboxStatus.Sent, groupId = "g1"),
                ),
                friends = Friends,
                groups = Groups,
            ),
            SnackbarHostState(),
            onBack = {}, onRetry = {}, onDismiss = {},
            now = Now,
        )
    }

    @Test
    fun sendingEmpty() = capture("sending_empty") {
        SendingScreen(SendingUiState(), SnackbarHostState(), onBack = {}, onRetry = {}, onDismiss = {}, now = Now)
    }

    /** Suspended: the notice under the hero; no streak yet, so no streak tile. */
    @Test
    @Config(qualifiers = "w411dp-h1500dp-xxhdpi")
    fun profileSuspended() = capture("profile_suspended") {
        ProfileScreen(
            state = ProfileUiState(
                profile = Load.Loaded(DiscordProfile("Augie", "augie", null, null, false)),
                safety = SafetyStatus.Suspended,
                stats = ProfileStats(friends = 1, groups = 0, bestStreak = 0),
            ),
            account = Account,
            build = Build,
            snackbarHostState = SnackbarHostState(),
            navigation = profileNavigation,
            onRefresh = {}, onAcceptTerms = {}, onSignOut = {}, onOpenUrl = {},
        )
    }

    @Test
    @Config(qualifiers = "w411dp-h1100dp-xxhdpi")
    fun friendProfile() = capture("friend_profile") {
        FriendProfileScreen(
            state = FriendProfileUiState(
                profile = Load.Loaded(
                    DiscordProfile(
                        "Riley", "riley", null,
                        DiscordCosmetics(null, 0x1F6F5Cu, null, GuildTag("WSP", null), null, listOf("HypeSquad Balance", "Active Developer"), Now),
                        needsRefresh = false,
                    ),
                ),
                friend = Friends.first().copy(discordId = "100000000000000004"),
                unread = listOf(InboxItem("d1", "m1", "u4", "Riley", Now.minusSeconds(300), MediaKind.VIDEO), InboxItem("d2", "m2", "u4", "Riley", Now.minusSeconds(60), MediaKind.PHOTO)),
                encryption = ConversationEncryption.PostQuantum,
            ),
            userId = "u4",
            name = "Riley",
            myId = "me",
            snackbarHostState = SnackbarHostState(),
            onBack = {}, onOpenWhisps = {}, onSend = {}, onDiscord = {}, onRemove = {}, onReport = {}, onBlock = {},
            now = Now,
        )
    }

    @Test
    fun account() = capture("account") {
        AccountScreen(Account, DeleteState.Failed(UiError.Offline), onBack = {}, onDelete = {}, onDismissError = {})
    }

    @Test
    fun devices() = capture("devices") {
        DevicesScreen(
            DevicesUiState(
                devices = Load.Loaded(
                    listOf(
                        RegisteredDevice("d1", "Pixel 9", Now.minusSeconds(86_400 * 30), isCurrent = true),
                        RegisteredDevice("d2", "iPhone", Now.minusSeconds(86_400 * 200), isCurrent = false),
                    ),
                ),
            ),
            SnackbarHostState(),
            onBack = {}, onRevoke = {}, onRetry = {},
            now = Now,
        )
    }

    /** Loading: placeholder rows in the shape of what is coming, never a lone spinner. */
    @Test
    fun devicesLoadingDark() = capture("devices_loading_dark", dark = true) {
        DevicesScreen(DevicesUiState(devices = Load.Loading), SnackbarHostState(), onBack = {}, onRevoke = {}, onRetry = {}, now = Now)
    }

    @Test
    fun groupLoadingDark() = capture("group_loading_dark", dark = true) {
        GroupScreen(
            state = GroupUiState(details = Load.Loading),
            initialName = "climbing crew",
            myId = "me",
            onBack = {}, onRefresh = {}, onOpen = {}, onSend = {}, onSettings = {},
            now = Now,
        )
    }

    @Test
    fun createGroupLoadingDark() = capture("create_group_loading_dark", dark = true) {
        MemberPickerScreen(
            MemberPickerUiState(friends = Load.Loading),
            creating = true,
            canSubmit = false,
            onBack = {}, onName = {}, onQuery = {}, onToggle = {}, onSubmit = {}, onRetry = {},
        )
    }

    @Test
    fun encryptionConfirm() = capture("encryption_confirm") {
        EncryptionRecoveryScreen(EncryptionResetState.Confirm("d1", 2), onBack = {}, onStart = {}, onConfirm = {}, onCancel = {})
    }

    @Test
    fun blocked() = capture("blocked") {
        BlockedAccountsScreen(
            BlockedUiState(users = Load.Loaded(listOf(whisp.chat.core.BlockedUser("u-spam", "Definitely Not Spam", null)))),
            SnackbarHostState(), {}, {}, {},
        )
    }

    @Test
    fun encryptionDone() = capture("encryption_done") {
        EncryptionRecoveryScreen(EncryptionResetState.Done, onBack = {}, onStart = {}, onConfirm = {}, onCancel = {})
    }

    @Test
    fun encryptionChanged() = capture("encryption_changed") {
        EncryptionRecoveryScreen(EncryptionResetState.Changed, onBack = {}, onStart = {}, onConfirm = {}, onCancel = {})
    }

    @Test
    fun blockedEmpty() = capture("blocked_empty") {
        BlockedAccountsScreen(BlockedUiState(users = Load.Loaded(emptyList())), SnackbarHostState(), {}, {}, {})
    }

    @Test
    fun notifications() = capture("notifications") {
        NotificationSettingsScreen(
            NotificationsUiState(preferences = Load.Loaded(NotificationPreferences(messages = true, friendActivity = false))),
            permitted = false,
            pushConfigured = false,
            onBack = {}, onTurnOn = {}, onMessages = {}, onFriendActivity = {}, onRetry = {},
        )
    }

    @Test
    fun notificationsOnDark() = capture("notifications_on_dark", dark = true) {
        NotificationSettingsScreen(
            NotificationsUiState(preferences = Load.Loaded(NotificationPreferences(messages = true, friendActivity = false))),
            permitted = true,
            pushConfigured = true,
            onBack = {}, onTurnOn = {}, onMessages = {}, onFriendActivity = {}, onRetry = {},
        )
    }

    @Test
    fun onboardingCamera() = capture("onboarding_camera") {
        OnboardingScreen(OnboardingState.Permission(PermissionStep.Camera, 0, 3), {}, {}, {}, {}, {})
    }

    @Test
    fun onboardingPolicyDark() = capture("onboarding_policy_dark", dark = true) {
        OnboardingScreen(OnboardingState.Policy(), {}, {}, {}, {}, {})
    }

    @Test
    fun onboardingPolicyCheckFailed() = capture("onboarding_policy_check_failed") {
        OnboardingScreen(OnboardingState.Policy(problem = PolicyProblem.CheckFailed(UiError.Offline)), {}, {}, {}, {}, {})
    }

    @Test
    fun reportForm() = capture("report") {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxSize().padding(top = 24.dp)) {
                ReportForm(
                    SafetyPrompt.Report(SafetyUser("u4", "Riley"), reason = ReportReason.HARASSMENT, details = "Keeps sending threats"),
                    onReason = {}, onDetails = {}, onSubmit = {},
                )
            }
        }
    }

    @Composable
    private fun Shell(selected: TopLevel, unread: Int = 0, chrome: ChromeMode = ChromeMode.Docked, content: @Composable () -> Unit) {
        NavigationShell(selected = selected, chrome = chrome, unreadCount = unread, account = Account, onSelect = {}, content = content)
    }

    @Composable
    private fun SendSheet(picker: RecipientPicker, sent: Boolean = false) {
        // The sheet lives in the camera's always-dark scope.
        WhispDarkScope {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.fillMaxSize().padding(top = 24.dp)) {
                    SendSheetContent(
                        picker = picker,
                        onQueryChange = {},
                        onToggle = {},
                        onToggleGroup = {},
                        onRetryFriends = {},
                        onSend = {},
                        sent = sent,
                        thumbnail = { FakeViewfinder() },
                        now = Now,
                    )
                }
            }
        }
    }

    private companion object {
        /** A portrait "photo": a tall gradient with a bright subject band, so fitting shows. */
        val PortraitPhoto: androidx.compose.ui.graphics.ImageBitmap by lazy {
            val bitmap = androidx.compose.ui.graphics.ImageBitmap(360, 640)
            val canvas = androidx.compose.ui.graphics.Canvas(bitmap)
            val paint = androidx.compose.ui.graphics.Paint().apply {
                shader = androidx.compose.ui.graphics.LinearGradientShader(
                    androidx.compose.ui.geometry.Offset(0f, 0f),
                    androidx.compose.ui.geometry.Offset(0f, 640f),
                    listOf(Color(0xFF1B2A4A), Color(0xFFE0864A), Color(0xFF4A2A1B)),
                )
            }
            canvas.drawRect(0f, 0f, 360f, 640f, paint)
            canvas.drawCircle(androidx.compose.ui.geometry.Offset(180f, 300f), 90f, androidx.compose.ui.graphics.Paint().apply { color = Color(0xFFF6E7C8) })
            bitmap
        }
        val Now: Instant = Instant.parse("2026-12-05T12:00:00Z")
        val Build = BuildInfo("0.3.0 (1)", "0.1.0", "whisp.chat.dev", "http://10.0.2.2:3000", true, false, null, "2026-09-21.1", true)
        val Account = Account("me", "Augie", null, "augie")
        val PreviewMedia = CapturedMedia(File("/capture.jpg"), MediaKind.PHOTO)
        val Friends = listOf(
            Friend(
                "u4", "Riley", null, 41u,
                unreadCount = 2u,
                activity = FriendActivity.Received(MediaKind.VIDEO, Now.minusSeconds(300), unread = true),
            ),
            Friend(
                "u1", "Avery", null, 12u,
                streakExpiresAt = Now.plusSeconds(2 * 3_600),
                activity = FriendActivity.Sent(MediaKind.PHOTO, Now.minusSeconds(3_600), opened = true),
            ),
            Friend(
                "u2", "Jordan", null, 3u,
                activity = FriendActivity.Sending(MediaKind.PHOTO, PendingSendState.UPLOADING),
            ),
            Friend("u3", "Sam", null, 0u, activity = FriendActivity.SendFailed(MediaKind.PHOTO, FailureReason.EXPIRED)),
            Friend(
                "u5", "Morgan", null, 0u,
                activity = FriendActivity.Received(MediaKind.PHOTO, Now.minusSeconds(90_000), unread = false),
            ),
            Friend(
                "u7", "Casey", null, 0u,
                activity = FriendActivity.Sending(MediaKind.PHOTO, PendingSendState.BLOCKED),
            ),
            Friend("u6", "Quinn", null, 0u, encryptionReady = false),
        )
        val Groups = listOf(
            GroupSummary(
                "g1", "climbing crew", 4u,
                listOf(GroupMemberAvatar("u1", null), GroupMemberAvatar("u2", null), GroupMemberAvatar("u4", null)),
                Now.minusSeconds(900), lastSentByMe = false, unreadCount = 3u,
            ),
            GroupSummary("g2", "roommates", 2u, listOf(GroupMemberAvatar("u5", null)), null, false, 0u),
        )
        val GroupDetailsSample = GroupDetails(
            "g1", "climbing crew", "u1",
            listOf(
                GroupMember("me", "Augie", null, null),
                GroupMember("u1", "Avery", null, null),
                GroupMember("u2", "Jordan", null, null),
                GroupMember("u4", "Riley", null, null),
            ),
        )
        val ViewerItems = listOf("d1", "d2", "d3").map {
            ViewerItem(it, "u1", "Avery", SendTarget.Friend("u1", "Avery"), receivedAtMillis = Now.minusSeconds(120).toEpochMilli())
        }
        val HearthSample = Hearth(
            count = 3,
            faces = listOf(HearthFace("u10", "maya", null), HearthFace("u11", "theo", null), HearthFace("u4", "Riley", null)),
        )
        val RailFriends = listOf(
            Friend(
                "u10", "maya", null, 41u,
                unreadCount = 3u,
                activity = FriendActivity.Received(MediaKind.PHOTO, Now.minusSeconds(120), unread = true),
            ),
            Friend(
                "u11", "theo", null, 5u,
                unreadCount = 1u,
                activity = FriendActivity.Received(MediaKind.VIDEO, Now.minusSeconds(600), unread = true),
            ),
            Friend(
                "u1", "avery", null, 12u,
                streakExpiresAt = Now.plusSeconds(2 * 3_600),
                activity = FriendActivity.Sent(MediaKind.PHOTO, Now.minusSeconds(60), opened = false),
            ),
        )
        val RailState = FriendsUiState(
            friends = RailFriends,
            groups = listOf(
                GroupSummary(
                    "g1", "climbing crew", 4u,
                    listOf(GroupMemberAvatar("u10", null, "maya"), GroupMemberAvatar("u11", null, "theo"), GroupMemberAvatar("u9", null)),
                    Now.minusSeconds(300), lastSentByMe = false, unreadCount = 2u,
                ),
            ),
            inbox = listOf(
                InboxItem("d1", "m1", "u10", "maya", Now.minusSeconds(240), MediaKind.PHOTO),
                InboxItem("d2", "m2", "u10", "maya", Now.minusSeconds(180), MediaKind.PHOTO),
                InboxItem("d3", "m3", "u10", "maya", Now.minusSeconds(120), MediaKind.PHOTO),
                InboxItem("d4", "m4", "u11", "theo", Now.minusSeconds(600), MediaKind.VIDEO),
            ),
            requestCount = 2,
            loading = false,
        )
        val StatusFriends = listOf(
            Friend("s1", "riley", null, 41u, unreadCount = 1u, activity = FriendActivity.Received(MediaKind.PHOTO, Now.minusSeconds(300), unread = true)),
            Friend("s2", "jules", null, 0u, unreadCount = 1u, activity = FriendActivity.Received(MediaKind.VIDEO, Now.minusSeconds(300), unread = true)),
            Friend("s3", "morgan", null, 0u, activity = FriendActivity.Received(MediaKind.PHOTO, Now.minusSeconds(90_000), unread = false)),
            Friend("s4", "avery", null, 12u, activity = FriendActivity.Sent(MediaKind.PHOTO, Now.minusSeconds(60), opened = false)),
            Friend("s5", "kai", null, 7u, activity = FriendActivity.Sent(MediaKind.VIDEO, Now.minusSeconds(3_600), opened = true)),
            Friend("s6", "jordan", null, 3u, activity = FriendActivity.Sending(MediaKind.PHOTO, PendingSendState.UPLOADING)),
            Friend("s7", "noor", null, 0u, activity = FriendActivity.Sending(MediaKind.PHOTO, PendingSendState.RETRYING)),
            Friend(
                "s8", "casey", null, 4u,
                streakExpiresAt = Now.plusSeconds(3 * 3_600),
                activity = FriendActivity.Sending(MediaKind.PHOTO, PendingSendState.BLOCKED),
            ),
            Friend("s9", "sam", null, 0u, activity = FriendActivity.SendFailed(MediaKind.PHOTO, FailureReason.EXPIRED)),
            Friend("s10", "dave", null, 0u, activity = FriendActivity.SendFailed(MediaKind.PHOTO, FailureReason.RECIPIENT_UPDATE_REQUIRED)),
            Friend("s11", "carol", null, 0u),
        )
        val FriendsList = FriendsUiState(
            friends = Friends,
            groups = Groups,
            inbox = listOf(InboxItem("d1", "m1", "u4", "Riley", Now.minusSeconds(300), MediaKind.VIDEO)),
            outbox = listOf(
                OutboxItem("j2", MediaKind.PHOTO, listOf("u3"), Now, OutboxStatus.Blocked("Recipient keys missing", FailureReason.RECIPIENT_UPDATE_REQUIRED)),
            ),
            requestCount = 2,
            loading = false,
        )
    }
}
