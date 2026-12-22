package whisp.chat.screenshots

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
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
import whisp.chat.feature.camera.Ink
import whisp.chat.feature.camera.InkBrush
import whisp.chat.feature.camera.InkTool
import whisp.chat.feature.camera.Markup
import whisp.chat.feature.camera.MarkupCanvas
import whisp.chat.feature.camera.GallerySave
import whisp.chat.feature.camera.CaptureStage
import whisp.chat.feature.camera.CapturedMedia
import whisp.chat.feature.camera.FakeViewfinder
import whisp.chat.feature.camera.FlashMode
import whisp.chat.feature.camera.Hearth
import whisp.chat.feature.camera.HearthFace
import whisp.chat.feature.camera.Lens
import whisp.chat.feature.camera.LocalReviewLayout
import whisp.chat.feature.camera.ReviewLayout
import whisp.chat.feature.camera.ShutterState
import whisp.chat.feature.camera.ZoomState
import whisp.chat.feature.friends.AddFriendsActions
import whisp.chat.feature.friends.FriendCode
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
import whisp.chat.feature.safety.SafetyMenuButton
import whisp.chat.feature.safety.UserSafetyViewModel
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
import whisp.chat.R
import whisp.chat.testing.FakeCore
import whisp.chat.testing.Fixture
import whisp.chat.testing.Wallpaper
import whisp.chat.ui.app.ChromeMode
import whisp.chat.ui.app.NavigationShell
import whisp.chat.ui.app.Panes
import whisp.chat.ui.app.Route
import whisp.chat.ui.app.StartupFailedScreen
import whisp.chat.ui.app.TopLevel
import whisp.chat.ui.components.burnOut
import whisp.chat.ui.theme.SignalColor
import whisp.chat.ui.theme.SignalHue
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
        /** "Match my wallpaper" with this wallpaper; null is your color, here whisp violet. */
        wallpaper: Wallpaper? = null,
        contrast: WhispContrast = WhispContrast.Standard,
        content: @Composable () -> Unit,
    ) {
        compose.setContent {
            WhispTheme(
                darkTheme = dark, dynamicColor = false, reduceMotion = true, contrast = contrast,
                signal = if (wallpaper == null) SignalColor.Personal(SignalHue.Violet) else SignalColor.Wallpaper,
                accent = wallpaper?.accent,
            ) {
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
        Shell(TopLevel.Camera, unread = 3, chrome = ChromeMode.Paged) {
            CameraScreen(
                stage = CaptureStage.Viewfinder,
                account = Account,
                target = SendTarget.Friend("u-maya", "Maya Chen"),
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
            target = SendTarget.Friend("u-theo", "Theo Park"),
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
    fun markupEditor() = capture("markup_editor") {
        WhispDarkScope {
            Box(Modifier.fillMaxSize()) {
                MarkupCanvas(
                    markup = Markup().edit(
                        listOf(
                            Ink(InkBrush(InkTool.Ellipse), listOf(Offset(0.52f, 0.34f), Offset(0.78f, 0.46f))),
                            Ink(InkBrush(InkTool.Arrow), listOf(Offset(0.26f, 0.58f), Offset(0.52f, 0.47f))),
                        ),
                    ),
                    editing = true,
                    onChange = {},
                    onDone = {},
                    media = { FakeViewfinder() },
                    captions = {},
                )
            }
        }
    }

    @Test
    fun cameraReview() = review("camera_review", layout = ReviewLayout.Inline)

    @Test
    fun cameraReviewArc() {
        review("camera_review_arc")
        compose.onNodeWithContentDescription("Collapse tools").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/camera_review_arc_closed.png", ScreenshotOptions.compare)
    }

    @Test
    fun cameraReviewArcTarget() {
        review(
            "camera_review_arc_target",
            target = SendTarget.Friend("u-maya", "Maya Chen"), save = GallerySave.Saved,
        )
        compose.onNodeWithContentDescription("Collapse tools").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/camera_review_arc_target_closed.png", ScreenshotOptions.compare)
    }

    @Test
    @Config(qualifiers = "w960dp-h600dp-land-xhdpi")
    fun cameraReviewArcWide() = review(
        "camera_review_arc_wide", target = SendTarget.Friend("u-maya", "Maya Chen"),
    )

    @Test
    fun cameraReviewArcSaving() = review("camera_review_arc_saving", save = GallerySave.Saving)

    @Test
    fun cameraReviewArcSaved() {
        cameraNotice(
            "camera_review_arc_saved",
            CaptureStage.Review(PreviewMedia, gallerySave = GallerySave.Saved),
            CameraNotice(string(R.string.review_saved), CameraNotice.Tone.Done),
        )
    }

    @Test
    fun cameraReviewArcSending() = review(
        "camera_review_arc_sending",
        target = SendTarget.Friend("u-maya", "Maya Chen"), send = SendStatus.Enqueueing,
    )

    @Test
    fun cameraReviewWheel() {
        review("camera_review_wheel", layout = ReviewLayout.Wheel)
        compose.onNodeWithContentDescription("Expand tools").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/camera_review_wheel_open.png", ScreenshotOptions.compare)
    }

    /** The review with the shared fixture's captions, as iOS's caption editor shows them. */
    @Test
    fun captionEditor() = review(
        "caption_editor",
        Captions(Fixture.cameraCaptions.mapIndexed { i, (text, y) -> Caption(i + 1, text, y) }, nextId = Fixture.cameraCaptions.size + 1),
    )

    private fun review(
        name: String,
        captions: Captions = Captions(),
        layout: ReviewLayout? = null,
        target: SendTarget? = null,
        save: GallerySave = GallerySave.Ready,
        send: SendStatus = SendStatus.Idle,
    ) = capture(name) {
        CompositionLocalProvider(LocalReviewLayout provides (layout ?: LocalReviewLayout.current)) {
            CameraScreen(
                stage = CaptureStage.Review(
                    PreviewMedia, captions, RecipientPicker(FriendsState.Loaded(Friends, Groups), send = send),
                    gallerySave = save,
                ),
                account = Account,
                target = target,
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
    }

    /** Replying to a group: the camera aimed at it. */
    @Test
    fun cameraReplyTarget() = capture("camera_reply_target") {
        val group = Fixture.group(Fixture.cameraReplyTarget)
        Shell(TopLevel.Camera, unread = FriendsList.totalUnread, chrome = ChromeMode.Paged) {
            CameraScreen(
                stage = CaptureStage.Viewfinder,
                account = Account,
                target = SendTarget.Group(group.id, group.name),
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
        CameraNotice(string(R.string.send_queued_group, "Theo Park"), CameraNotice.Tone.Sending),
    )

    /** In review a notice drops in at the top center. */
    @Test
    fun reviewNotice() = cameraNotice(
        "review_notice",
        CaptureStage.Review(PreviewMedia, Captions(), RecipientPicker(FriendsState.Loaded(Friends, Groups))),
        CameraNotice(string(R.string.review_saved), CameraNotice.Tone.Done),
    )

    /** Review aimed at maya: the ember FAB names her; the toolbar is neutral dark. */
    @Test
    fun reviewTarget() = capture("review_target") {
        CameraScreen(
            stage = CaptureStage.Review(PreviewMedia, Captions(), RecipientPicker(FriendsState.Loaded(Friends, Groups)), gallerySave = GallerySave.Saved),
            account = Account,
            target = SendTarget.Friend("u-maya", "Maya Chen"),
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

    /** A whisp code in the viewfinder: Add them, above the zoom stops. */
    @Test
    fun viewfinderFriendCode() = capture("viewfinder_friend_code") {
        CameraScreen(
            stage = CaptureStage.Viewfinder,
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
            zoom = ZoomState(1f, 0.5f, 8f),
            viewfinderCode = "maya.chen",
        )
    }

    /** A photo of someone's whisp code: Add them, above the review's controls. */
    @Test
    fun reviewFriendCode() = capture("review_friend_code") {
        CameraScreen(
            stage = CaptureStage.Review(
                PreviewMedia, Captions(), RecipientPicker(FriendsState.Loaded(Friends, Groups)), friendCode = "maya.chen",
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

    /** Review aimed at a group whose name needs a second line: the button shows all of it. */
    @Test
    fun reviewTargetGroup() = capture("review_target_group") {
        CameraScreen(
            stage = CaptureStage.Review(PreviewMedia, Captions(), RecipientPicker(FriendsState.Loaded(Friends, Groups))),
            account = Account,
            target = SendTarget.Group("g-climb", "Climbing crew"),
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
                RecipientPicker(FriendsState.Loaded(Friends, Groups), selectedIds = listOf("u-theo"), send = SendStatus.Enqueueing),
            ),
            account = Account,
            target = SendTarget.Friend("u-theo", "Theo Park"),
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
        SendSheet(RecipientPicker(FriendsState.Loaded(Friends, Groups), selectedIds = listOf("u-theo")))
    }

    @Test
    fun sendSheetEmpty() = capture("send_sheet_empty") {
        SendSheet(RecipientPicker(FriendsState.Loaded(emptyList())))
    }

    @Test
    fun sendSheetSending() = capture("send_sheet_sending") {
        SendSheet(RecipientPicker(FriendsState.Loaded(Friends, Groups), selectedIds = listOf("u-maya", "u-theo"), send = SendStatus.Enqueueing))
    }

    @Test
    fun sendSheetSent() = capture("send_sheet_sent") {
        SendSheet(RecipientPicker(FriendsState.Loaded(Friends, Groups), selectedIds = listOf("u-maya")), sent = true)
    }

    @Test
    fun sendSheet() = capture("send_sheet") {
        SendSheet(RecipientPicker(FriendsState.Loaded(Friends, Groups), selectedIds = listOf("u-maya", "u-theo")))
    }

    @Test
    fun sendSheetGroup() = capture("send_sheet_group") {
        SendSheet(RecipientPicker(FriendsState.Loaded(Friends, Groups), selectedGroupId = "g-climb"))
    }

    @Test
    fun sendSheetDark() = capture("send_sheet_dark", dark = true) {
        SendSheet(
            RecipientPicker(
                FriendsState.Loaded(Friends),
                selectedIds = listOf("u-jordan"),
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
        Shell(TopLevel.Friends, unread = FriendsList.totalUnread) {
            FriendsScreen(FriendsList, Account, SnackbarHostState(), FriendsActions(), now = Now)
        }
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
        Shell(TopLevel.Friends, unread = FriendsList.totalUnread) {
            FriendsScreen(FriendsList, Account, SnackbarHostState(), FriendsActions(), now = Now)
        }
    }

    /** Partial delivery and paused sends: "needs update" and "Send paused · Tap to retry" rows. */
    @Test
    fun friendsDelivery() = capture("friends_delivery") {
        FriendsScreen(
            FriendsUiState(
                friends = Fixture.friends.filter { it.id in setOf("u-lena", "u-omar", "u-sam", "u-ava") },
                outbox = Fixture.outbox,
                loading = false,
            ),
            Account, SnackbarHostState(), FriendsActions(), now = Now,
        )
    }

    @Test
    fun sendSheetNeedsUpdate() = capture("send_sheet_needs_update") {
        SendSheet(
            RecipientPicker(
                FriendsState.Loaded(Friends.filter { it.id in setOf("u-lena", "u-theo", "u-jordan") }.sortedBy { it.id != "u-lena" }),
                selectedIds = listOf("u-theo"),
            ),
        )
    }

    /** Three friends, one waiting: the footer asks for more friends (as iOS friends-few). */
    @Test
    @Config(qualifiers = "w411dp-h1080dp-xxhdpi")
    fun friendsFew() = capture("friends_few") {
        val few = FriendsUiState(
            friends = Fixture.friends.filter { it.id in setOf("u-maya", "u-jordan", "u-noah") },
            inbox = Fixture.inbox.filter { it.senderId == "u-maya" },
            loading = false,
        )
        Shell(TopLevel.Friends, unread = few.totalUnread) {
            FriendsScreen(few, Account, SnackbarHostState(), FriendsActions(), now = Now)
        }
    }

    /** Everything opened: no rail, the hearth cold. */
    @Test
    fun friendsNothingUnread() = capture("friends_nothing_unread") {
        val read = FriendsList.copy(
            friends = Fixture.friends.map { f ->
                val activity = f.activity
                f.copy(
                    unreadCount = 0u,
                    activity = if (activity is FriendActivity.Received && activity.unread) activity.copy(unread = false) else activity,
                )
            },
            groups = Fixture.groups.map { it.copy(unreadCount = 0u) },
            inbox = emptyList(),
        )
        Shell(TopLevel.Friends) {
            FriendsScreen(read, Account, SnackbarHostState(), FriendsActions(), now = Now)
        }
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
            SendSheet(RecipientPicker(FriendsState.Loaded(Friends, Groups), selectedIds = listOf("u-maya", "u-theo")))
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
            state = ViewerUiState.Showing(OpenedWhisp("d-1", "md-1", "u-maya", MediaKind.PHOTO, "/whisp.jpg"), ViewerPosition(0, 2)),
            items = ViewerItems,
            onDrawn = {},
            onDisplayed = {},
            onNext = {},
            onClose = {},
            onRetry = {},
            now = Now,
            image = { _, _, displayed -> Shown(displayed) { FakeViewfinder() } },
            safetyMenu = { ViewerSafetyMenu(it) },
        )
    }

    /** Wide windows fit the portrait photo whole over a blurred copy of itself. */
    @Test
    @Config(qualifiers = "w900dp-h640dp-xhdpi")
    fun viewerWide() = capture("viewer_wide") {
        ViewerScreen(
            state = ViewerUiState.Showing(OpenedWhisp("d-1", "md-1", "u-maya", MediaKind.PHOTO, "/whisp.jpg"), ViewerPosition(0, 2)),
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
        from = ViewerUiState.Showing(OpenedWhisp("d-1", "md-1", "u-maya", MediaKind.PHOTO, "/d1.jpg"), ViewerPosition(0, 2)),
        to = ViewerUiState.Showing(OpenedWhisp("d-2", "md-2", "u-maya", MediaKind.PHOTO, "/d2.jpg"), ViewerPosition(1, 2)),
        afterMs = 320,
    )

    /** Tapping ahead of the next whisp's decryption: its sender's face waits beneath the burn. */
    @Test
    fun viewerAdvanceOpeningBurnMid() = viewerFrame(
        "viewer_advance_opening_burn_mid",
        from = ViewerUiState.Showing(OpenedWhisp("d-1", "md-1", "u-maya", MediaKind.PHOTO, "/d1.jpg"), ViewerPosition(0, 2)),
        to = ViewerUiState.Opening(ViewerPosition(1, 2)),
        afterMs = 500,
    )

    /** Tapping past the last whisp: it burns over Friends, never over an empty backdrop. */
    @Test
    fun viewerLastBurnMid() = viewerFrame(
        "viewer_last_burn_mid",
        from = ViewerUiState.Showing(OpenedWhisp("d-1", "md-1", "u-maya", MediaKind.PHOTO, "/d1.jpg"), ViewerPosition(0, 1)),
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
            state = ViewerUiState.Showing(OpenedWhisp("gd-1", "mgd-1", "u-theo", MediaKind.PHOTO, "/whisp.jpg", groupId = "g-climb"), ViewerPosition(0, 2)),
            items = listOf(
                ViewerItem("gd-1", "u-theo", "Theo Park", SendTarget.Group("g-climb", "Climbing crew"), receivedAtMillis = Now.minusSeconds(900).toEpochMilli()),
                ViewerItem("gd-2", "u-maya", "Maya Chen", SendTarget.Group("g-climb", "Climbing crew"), receivedAtMillis = Now.minusSeconds(3_000).toEpochMilli()),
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
                OpenedWhisp("d-3", "md-3", "u-priya", MediaKind.VIDEO, "/whisp.mp4", durationMs = 8_000uL),
                ViewerPosition(0, 1),
            ),
            items = listOf(ViewerItem("d-3", "u-priya", "Priya Natarajan", SendTarget.Friend("u-priya", "Priya Natarajan"), receivedAtMillis = Now.minusSeconds(10_800).toEpochMilli())),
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
    fun viewerFailed() = viewerFailure("viewer_failed", UiError.Offline, ViewerPosition(0, 2))

    /** Opened while the update from the old app is still finishing. */
    @Test
    fun viewerFinishingUpdate() = viewerFailure("viewer_finishing_update", UiError.FinishingUpdate, ViewerPosition(0, 1))

    /** A core without viewing yet. */
    @Test
    fun viewerNotAvailable() = viewerFailure("viewer_not_available", UiError.NotAvailableYet, ViewerPosition(0, 1))

    /** Decrypted, but the video won't play: Try again reuses this file. */
    @Test
    fun viewerUnplayableVideo() = viewerState(
        "viewer_unplayable_video",
        ViewerUiState.Unreadable(MediaKind.VIDEO, ViewerPosition(0, 2)),
    )

    /** Decrypted, but the photo won't decode: Try again reuses this file. */
    @Test
    fun viewerUnreadablePhoto() = viewerState(
        "viewer_unreadable_photo",
        ViewerUiState.Unreadable(MediaKind.PHOTO, ViewerPosition(0, 1)),
    )

    private fun viewerFailure(name: String, error: UiError, position: ViewerPosition) =
        viewerState(name, ViewerUiState.Failed(error, position))

    private fun viewerState(name: String, state: ViewerUiState) = capture(name) {
        val position = when (state) {
            is ViewerUiState.Failed -> state.position
            is ViewerUiState.Unreadable -> state.position
            else -> ViewerPosition(0, 1)
        }
        ViewerScreen(
            state,
            items = ViewerItems.take(position.count),
            onDrawn = {},
            onDisplayed = {},
            onNext = {},
            onClose = {},
            onRetry = {},
            now = Now,
            safetyMenu = { ViewerSafetyMenu(it) },
        )
    }

    /** The viewer's header overflow (Report, Block), as the app wires it. */
    @Composable
    private fun ViewerSafetyMenu(index: Int) {
        ViewerItems.getOrNull(index)?.let { item ->
            SafetyMenuButton(SafetyUser(item.senderId, item.senderName.orEmpty()), Safety, tint = Color.White)
        }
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

    /** A results state with a stranger, a pending request and a friend (the shared directory). */
    @Test
    fun addFriends() = capture("add_friends") {
        AddFriendsScreen(
            AddFriendsUiState(query = "a", search = UserSearch.Results("a", Fixture.directory), requests = Fixture.requests),
            SnackbarHostState(),
            AddFriendsActions(),
        )
    }

    @Test
    fun addFriendsSearching() = capture("add_friends_searching") {
        AddFriendsScreen(
            AddFriendsUiState(query = "bea", search = UserSearch.Searching("bea"), requests = Fixture.requests.take(1)),
            SnackbarHostState(),
            AddFriendsActions(),
        )
    }

    @Test
    fun addFriendsDarkLargeText() = capture("add_friends_dark_large_text", dark = true, fontScale = 2f) {
        AddFriendsScreen(
            AddFriendsUiState(requests = Fixture.requests.take(1)),
            SnackbarHostState(),
            AddFriendsActions(),
            username = Fixture.account.discordUsername,
        )
    }

    /** Nothing typed and nobody asking: the invitation with your shareable @username fills the page. */
    @Test
    fun addFriendsIdle() = capture("add_friends_idle") {
        AddFriendsScreen(AddFriendsUiState(), SnackbarHostState(), AddFriendsActions(), username = Fixture.account.discordUsername)
    }

    @Test
    fun addFriendsRequestsDark() = capture("add_friends_requests_dark", dark = true) {
        AddFriendsScreen(
            AddFriendsUiState(requests = Fixture.requests),
            SnackbarHostState(),
            AddFriendsActions(),
            username = Fixture.account.discordUsername,
        )
    }

    @Test
    fun addFriendsNoResults() = capture("add_friends_no_results") {
        AddFriendsScreen(
            AddFriendsUiState(query = "mayaa", search = UserSearch.Results("mayaa", emptyList()), requests = Fixture.requests),
            SnackbarHostState(),
            AddFriendsActions(),
        )
    }

    /** Your own @username in the field (from typing or a scanned code): it's you, with My code. */
    @Test
    fun addFriendsYourself() = capture("add_friends_yourself") {
        val username = Fixture.account.discordUsername.orEmpty()
        AddFriendsScreen(
            AddFriendsUiState(query = username, search = UserSearch.Yourself(username)),
            SnackbarHostState(),
            AddFriendsActions(),
            username = username,
        )
    }

    /** My code, as the sheet shows it, dark so the code's white card shows. */
    @Test
    fun friendCodeDark() = capture("friend_code_dark", dark = true) {
        val username = Fixture.account.discordUsername.orEmpty()
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            FriendCode(username, "whisp://add/$username", Modifier.padding(vertical = 24.dp))
        }
    }

    @Test
    fun groupNothingNewDark() = capture("group_nothing_new_dark", dark = true) {
        Shell(TopLevel.Friends) {
            GroupScreen(
                state = GroupUiState(details = Load.Loaded(GroupDetailsSample)),
                initialName = "Climbing crew",
                myId = Account.id,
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
                name = "Family time at the lake",
                encryption = ConversationEncryption.PostQuantum,
            ),
            myId = Account.id,
            snackbarHostState = SnackbarHostState(),
            onBack = {}, onNameChange = {}, onRename = {}, onAddMembers = {}, onLeave = {}, onRetry = {},
            safetyMenu = { SafetyMenuButton(it, Safety) },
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
                backStack = listOf<NavKey>(Route.Friends, Route.Group("g-climb", "Climbing crew")),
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
                                unread = Fixture.groupInbox,
                            ),
                            initialName = "Climbing crew",
                            myId = Account.id,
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
    fun group() = capture("group") { GroupContent() }

    @Test
    fun groupLargeText() = capture("group_large_text", fontScale = 2f) { GroupContent() }

    @Composable
    private fun GroupContent() {
        GroupScreen(
            state = GroupUiState(
                details = Load.Loaded(GroupDetailsSample),
                unread = Fixture.groupInbox,
            ),
            initialName = "Climbing crew",
            myId = Account.id,
            onBack = {}, onRefresh = {}, onOpen = {}, onSend = {}, onSettings = {},
            now = Now,
        )
    }

    @Test
    fun groupSettings() = capture("group_settings") {
        GroupSettingsScreen(
            GroupSettingsUiState(
                details = Load.Loaded(GroupDetailsSample),
                name = "Climbing crew",
                encryption = Fixture.groupEncryption("g-climb"),
            ),
            myId = Account.id,
            snackbarHostState = SnackbarHostState(),
            onBack = {}, onNameChange = {}, onRename = {}, onAddMembers = {}, onLeave = {}, onRetry = {},
            safetyMenu = { SafetyMenuButton(it, Safety) },
        )
    }

    @Test
    fun createGroup() = capture("create_group") {
        MemberPickerScreen(
            MemberPickerUiState(friends = Load.Loaded(Friends.sortedBy { it.name.lowercase() })),
            creating = true,
            canSubmit = false,
            onBack = {}, onName = {}, onQuery = {}, onToggle = {}, onSubmit = {}, onRetry = {},
        )
    }

    @Test
    fun createGroupName() = capture("create_group_name") {
        MemberPickerScreen(
            MemberPickerUiState(friends = Load.Loaded(Friends.sortedBy { it.name.lowercase() }), selected = listOf("u-maya", "u-theo"), name = "weekend", step = PickerStep.Name),
            creating = true,
            canSubmit = true,
            onBack = {}, onName = {}, onQuery = {}, onToggle = {}, onSubmit = {}, onRetry = {},
        )
    }

    @Test
    fun groupAddMembers() = capture("group_add_members") {
        MemberPickerScreen(
            MemberPickerUiState(friends = Load.Loaded(Friends), existing = Fixture.groupDetails.getValue("g-climb").members.map { it.id }.toSet(), selected = listOf("u-noah"), groupName = "Climbing crew"),
            creating = false,
            canSubmit = true,
            onBack = {}, onName = {}, onQuery = {}, onToggle = {}, onSubmit = {}, onRetry = {},
        )
    }

    @Test
    fun groupAddMembersEveryone() = capture("group_add_members_everyone") {
        MemberPickerScreen(
            MemberPickerUiState(friends = Load.Loaded(Friends), existing = Friends.map { it.id }.toSet(), groupName = "Climbing crew"),
            creating = false,
            canSubmit = false,
            onBack = {}, onName = {}, onQuery = {}, onToggle = {}, onSubmit = {}, onRetry = {},
        )
    }

    private val profileNavigation = ProfileNavigation({}, {}, {}, {}, {})

    /** Terms required, with the account's cosmetics and stats (as iOS profile-terms). */
    @Test
    fun profile() = capture("profile") {
        ProfileScreen(
            state = ProfileUiState(
                profile = Load.Loaded(DiscordProfile(Account.name, Account.discordUsername, null, Fixture.cosmetics(Account.id), needsRefresh = false)),
                safety = SafetyStatus.AcceptanceRequired("2026-09-21.1"),
                stats = ProfileStats.of(Fixture.friends, Fixture.groups),
            ),
            account = Account,
            build = Build,
            snackbarHostState = SnackbarHostState(),
            navigation = profileNavigation,
            onRefresh = {}, onAcceptTerms = {}, onSignOut = {}, onOpenUrl = {},
        )
    }

    /** Allowed, with stats and the Sending row (as iOS profile). */
    @Test
    fun profileSending() = capture("profile_sending") {
        ProfileScreen(
            state = ProfileUiState(
                profile = Load.Loaded(DiscordProfile(Account.name, Account.discordUsername, null, Fixture.cosmetics(Account.id), needsRefresh = false)),
                safety = SafetyStatus.Allowed,
                stats = ProfileStats.of(Fixture.friends, Fixture.groups),
                outbox = OutboxSummary.of(Fixture.outbox),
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
                profile = Load.Loaded(DiscordProfile("Alex Rivera", "alexr", null, null, false)),
                safety = SafetyStatus.Allowed,
                stats = ProfileStats.of(Fixture.friends, Fixture.groups),
                outbox = OutboxSummary.of(Fixture.outbox),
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
            SendingUiState(items = Fixture.outbox, friends = Friends, groups = Groups),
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
                profile = Load.Loaded(DiscordProfile("Alex Rivera", "alexr", null, null, false)),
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
    fun friendActions() {
        compose.setContent {
            WhispTheme(darkTheme = true, dynamicColor = false, reduceMotion = true, contrast = WhispContrast.Standard) {
                whisp.chat.feature.friends.FriendMenu(
                    Fixture.friend("u-maya"), null, Account.id, onDismiss = {}, onView = {},
                    onSend = {}, onHistory = {}, onProfile = {}, onRetry = null, onRemove = {}, onReport = {}, onBlock = {},
                )
            }
        }
        compose.waitForIdle()
        captureScreenRoboImage("src/test/screenshots/friend_actions.png", ScreenshotOptions.compare)
    }

    @Test
    @Config(qualifiers = "w411dp-h1100dp-xxhdpi")
    fun friendProfile() = friendProfile("friend_profile", "u-maya", ConversationEncryption.PostQuantum)

    /** A friend on an older whisp: the conversation falls back to classical encryption (as iOS, Noah). */
    @Test
    @Config(qualifiers = "w411dp-h1100dp-xxhdpi")
    fun friendProfileDowngraded() = friendProfile("friend_profile_downgraded", "u-noah", ConversationEncryption.Downgraded(listOf("u-noah")))

    private fun friendProfile(name: String, id: String, encryption: ConversationEncryption) = capture(name) {
        val friend = Fixture.friend(id)
        FriendProfileScreen(
            state = FriendProfileUiState(
                profile = Load.Loaded(
                    DiscordProfile(friend.name, friend.name.substringBefore(' ').lowercase(), null, Fixture.cosmetics("u-maya"), needsRefresh = false),
                ),
                friend = friend.copy(
                    discordId = "100000000000000001",
                    stats = whisp.chat.core.FriendshipStats(Instant.ofEpochSecond(1734264000), 142u, 128u, 21u),
                ),
                unread = Fixture.inbox.filter { it.senderId == id }.sortedBy { it.receivedAt },
                encryption = encryption,
            ),
            userId = id,
            name = friend.name,
            myId = Account.id,
            snackbarHostState = SnackbarHostState(),
            onBack = {}, onOpenWhisps = {}, onSend = {}, onDiscord = {}, onRemove = {}, onReport = {}, onBlock = {}, onHistory = { _, _ -> },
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
                devices = Load.Loaded(Fixture.devices),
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
            initialName = "Climbing crew",
            myId = Account.id,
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
            BlockedUiState(users = Load.Loaded(Fixture.blocked)),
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
            NotificationsUiState(preferences = Load.Loaded(Fixture.notificationPreferences)),
            permitted = false,
            pushConfigured = false,
            onBack = {}, onTurnOn = {}, onMessages = {}, onFriendActivity = {}, onRetry = {},
        )
    }

    @Test
    fun notificationsOnDark() = capture("notifications_on_dark", dark = true) {
        NotificationSettingsScreen(
            NotificationsUiState(preferences = Load.Loaded(Fixture.notificationPreferences)),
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
    fun onboardingMicrophone() = capture("onboarding_microphone") {
        OnboardingScreen(OnboardingState.Permission(PermissionStep.Microphone, 1, 3), {}, {}, {}, {}, {})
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
                    SafetyPrompt.Report(SafetyUser("u-maya", "Maya Chen"), reason = ReportReason.HARASSMENT, details = "Keeps sending threats"),
                    onReason = {}, onDetails = {}, onSubmit = {},
                )
            }
        }
    }

    @Composable
    private fun Shell(selected: TopLevel, unread: Int = 0, chrome: ChromeMode = ChromeMode.Docked, content: @Composable () -> Unit) {
        NavigationShell(
            selected = selected, chrome = chrome, unreadCount = unread, account = Account, onSelect = {},
            overMedia = { if (selected == TopLevel.Camera) 1f else 0f }, content = content,
        )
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

    /** A string as the app shows it (camera notices use the real copy). */
    private fun string(id: Int, vararg args: Any): String =
        org.robolectric.RuntimeEnvironment.getApplication().getString(id, *args)

    /** Everything below is the shared fixture (docs/native/fixtures.json), as on iOS. */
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
        val Now: Instant get() = Fixture.now

        /** Menus only: nothing is reported or blocked in a render. */
        val Safety by lazy { UserSafetyViewModel(FakeCore()) }
        val Account get() = Fixture.account
        val Build = BuildInfo("0.3.0 (1)", "0.1.0", "whisp.chat.dev", "http://10.0.2.2:3000", true, false, null, "2026-09-21.1", true)
        val PreviewMedia = CapturedMedia(File("/capture.jpg"), MediaKind.PHOTO)
        val Friends: List<Friend> get() = Fixture.friends
        val Groups: List<GroupSummary> get() = Fixture.groups
        val GroupDetailsSample: GroupDetails get() = Fixture.groupDetails.getValue("g-climb")

        /** The viewer: Maya's two photos, oldest first. */
        val ViewerItems: List<ViewerItem>
            get() = Fixture.viewerDeliveries.map { id ->
                val item = Fixture.inbox.first { it.deliveryId == id }
                ViewerItem(
                    id, item.senderId, item.senderName,
                    SendTarget.Friend(item.senderId, item.senderName.orEmpty()),
                    receivedAtMillis = item.receivedAt.toEpochMilli(),
                )
            }

        /** The camera's hearth: everyone with whisps waiting. */
        val HearthSample: Hearth
            get() = Hearth(
                count = FriendsList.totalUnread,
                faces = FriendsList.newRail.mapNotNull { item ->
                    when (item) {
                        is whisp.chat.feature.friends.RailItem.FromFriend -> HearthFace(item.friend.id, item.friend.name, null)
                        else -> null
                    }
                },
            )

        /** Friends main: the whole roster, both groups, the inbox and the outbox (one active, one paused, one needs-update send). */
        val FriendsList: FriendsUiState
            get() = FriendsUiState(
                friends = Fixture.friends,
                groups = Fixture.groups,
                inbox = Fixture.inbox + Fixture.groupInbox,
                outbox = Fixture.outbox,
                requestCount = Fixture.requests.size,
                loading = false,
            )

        /** The rail and the shell: the same state as Friends main. */
        val RailState: FriendsUiState get() = FriendsList

        /** Every row state in the grammar, nothing else on screen. */
        val StatusFriends: List<Friend> get() = Fixture.friends
    }
}
