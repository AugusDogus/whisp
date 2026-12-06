package whisp.chat.screenshots

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.Account
import whisp.chat.core.ConversationEncryption
import whisp.chat.core.FailureReason
import whisp.chat.core.Friend
import whisp.chat.core.InboxItem
import whisp.chat.core.MediaKind
import whisp.chat.core.OpenedWhisp
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxStatus
import whisp.chat.data.UiError
import whisp.chat.feature.auth.SignInProblem
import whisp.chat.feature.auth.SignInScreen
import whisp.chat.feature.auth.SignInUiState
import whisp.chat.feature.camera.CameraActions
import whisp.chat.feature.camera.CameraAvailability
import whisp.chat.feature.camera.CameraScreen
import whisp.chat.feature.camera.CaptureStage
import whisp.chat.feature.camera.FakeViewfinder
import whisp.chat.feature.camera.FlashMode
import whisp.chat.feature.camera.Lens
import whisp.chat.feature.camera.Caption
import whisp.chat.feature.camera.Captions
import whisp.chat.feature.camera.CapturedMedia
import whisp.chat.feature.camera.ShutterState
import whisp.chat.feature.friends.FriendsActions
import whisp.chat.feature.friends.FriendsScreen
import whisp.chat.feature.friends.FriendsUiState
import whisp.chat.feature.send.SendRefusal
import whisp.chat.feature.send.SendStatus
import whisp.chat.feature.send.SendTarget
import whisp.chat.feature.send.TermsDialog
import whisp.chat.feature.viewer.ViewerPosition
import whisp.chat.core.FriendActivity
import whisp.chat.core.DiscordCosmetics
import whisp.chat.core.DiscordProfile
import whisp.chat.core.GuildTag
import whisp.chat.core.NotificationPreferences
import whisp.chat.core.RegisteredDevice
import whisp.chat.core.ReportReason
import whisp.chat.core.SafetyStatus
import whisp.chat.feature.onboarding.OnboardingScreen
import whisp.chat.feature.onboarding.OnboardingState
import whisp.chat.feature.onboarding.PermissionStep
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
import whisp.chat.feature.profile.ProfileUiState
import whisp.chat.feature.safety.ReportForm
import whisp.chat.feature.safety.SafetyPrompt
import whisp.chat.feature.safety.SafetyUser
import whisp.chat.core.FriendRequest
import whisp.chat.core.GroupDetails
import whisp.chat.core.GroupMember
import whisp.chat.core.Relationship
import whisp.chat.core.UserSearchResult
import whisp.chat.feature.friends.AddFriendsActions
import whisp.chat.feature.friends.AddFriendsScreen
import whisp.chat.feature.friends.AddFriendsUiState
import whisp.chat.feature.friends.UserSearch
import whisp.chat.feature.groups.GroupScreen
import whisp.chat.feature.groups.GroupSettingsScreen
import whisp.chat.feature.groups.GroupSettingsUiState
import whisp.chat.feature.groups.GroupUiState
import whisp.chat.feature.groups.Load
import whisp.chat.feature.groups.MemberPickerScreen
import whisp.chat.feature.groups.MemberPickerUiState
import whisp.chat.core.GroupMemberAvatar
import whisp.chat.core.GroupSummary
import whisp.chat.core.PendingSendState
import whisp.chat.feature.send.FriendsState
import whisp.chat.feature.send.RecipientPicker
import whisp.chat.feature.send.SendSheetContent
import whisp.chat.feature.viewer.ViewerScreen
import whisp.chat.feature.viewer.ViewerUiState
import whisp.chat.migration.MigrationNotice
import whisp.chat.ui.theme.WhispTheme
import java.io.File
import java.time.Instant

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

    private fun capture(name: String, dark: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent { WhispTheme(darkTheme = dark, dynamicColor = false, reduceMotion = true, content = content) }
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
    fun camera() = capture("camera") {
        CameraScreen(
            stage = CaptureStage.Viewfinder,
            account = Account,
            target = null,
            unreadCount = 3,
            lens = Lens.Back,
            flash = FlashMode.Auto,
            availability = CameraAvailability.Ready,
            shutter = ShutterState.Idle,
            snackbarHostState = SnackbarHostState(),
            actions = CameraActions(),
            viewfinder = { FakeViewfinder() },
        )
    }

    @Test
    fun cameraRecording() = capture("camera_recording") {
        CameraScreen(
            stage = CaptureStage.Viewfinder,
            account = Account,
            target = SendTarget.Friend("u1", "Avery"),
            unreadCount = 0,
            lens = Lens.Back,
            flash = FlashMode.Off,
            availability = CameraAvailability.Ready,
            shutter = ShutterState.Recording(0.35f),
            snackbarHostState = SnackbarHostState(),
            actions = CameraActions(),
            viewfinder = { FakeViewfinder() },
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
            unreadCount = 0,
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

    @Test
    fun viewer() = capture("viewer") {
        ViewerScreen(
            state = ViewerUiState.Showing(OpenedWhisp("d1", "m1", "u1", MediaKind.PHOTO, "/whisp.jpg"), ViewerPosition(1, 3)),
            senderFor = { "Avery" },
            onDrawn = {},
            onDisplayed = {},
            onNext = {},
            onClose = {},
            onRetry = {},
            image = { _, _, _ -> FakeViewfinder() },
        )
    }

    @Test
    fun viewerVideo() = capture("viewer_video") {
        ViewerScreen(
            state = ViewerUiState.Showing(
                OpenedWhisp("d1", "m1", "u1", MediaKind.VIDEO, "/whisp.mp4", durationMs = 8_000uL),
                ViewerPosition(0, 1),
            ),
            senderFor = { "Riley" },
            onDrawn = {},
            onDisplayed = {},
            onNext = {},
            onClose = {},
            onRetry = {},
            video = { _, _, _, progress -> FakeViewfinder(); progress(0.4f) },
        )
    }

    @Test
    fun viewerFailed() = capture("viewer_failed") {
        ViewerScreen(
            ViewerUiState.Failed(UiError.Offline, ViewerPosition(0, 2)),
            senderFor = { "Avery" },
            onDrawn = {},
            onDisplayed = {},
            onNext = {},
            onClose = {},
            onRetry = {},
        )
    }

    @Test
    fun viewerAlreadyViewed() = capture("viewer_already_viewed") {
        ViewerScreen(
            ViewerUiState.Failed(UiError.Failure(FailureReason.ALREADY_VIEWED), ViewerPosition(0, 1)),
            senderFor = { "Avery" },
            onDrawn = {},
            onDisplayed = {},
            onNext = {},
            onClose = {},
            onRetry = {},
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
                    ),
                ),
                requests = listOf(FriendRequest("r1", "u9", "Zoe"), FriendRequest("r2", "u10", "Yan")),
            ),
            SnackbarHostState(),
            AddFriendsActions(),
        )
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
            MemberPickerUiState(friends = Load.Loaded(Friends), selected = listOf("u1", "u2"), name = "weekend"),
            creating = true,
            canSubmit = true,
            onBack = {}, onName = {}, onQuery = {}, onToggle = {}, onSubmit = {}, onRetry = {},
        )
    }

    private val profileNavigation = ProfileNavigation({}, {}, {}, {}, {}, {})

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
            build = BuildInfo("0.1.0 (1)", "0.1.0", "http://10.0.2.2:3000", "debug"),
            snackbarHostState = SnackbarHostState(),
            navigation = profileNavigation,
            onRefresh = {}, onAcceptTerms = {}, onSignOut = {}, onOpenUrl = {},
        )
    }

    @Test
    fun profileDark() = capture("profile_dark", dark = true) {
        ProfileScreen(
            state = ProfileUiState(profile = Load.Loaded(DiscordProfile("Augie", "augie", null, null, false)), safety = SafetyStatus.Allowed),
            account = Account,
            build = BuildInfo("0.1.0 (1)", "0.1.0", "http://10.0.2.2:3000", "debug"),
            snackbarHostState = SnackbarHostState(),
            navigation = profileNavigation,
            onRefresh = {}, onAcceptTerms = {}, onSignOut = {}, onOpenUrl = {},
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

    @Test
    fun encryptionConfirm() = capture("encryption_confirm") {
        EncryptionRecoveryScreen(EncryptionResetState.Confirm("d1", 2), onBack = {}, onStart = {}, onConfirm = {}, onCancel = {})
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
    fun onboardingCamera() = capture("onboarding_camera") {
        OnboardingScreen(OnboardingState.Permission(PermissionStep.Camera, 0, 3), {}, {}, {}, {}, {})
    }

    @Test
    fun onboardingPolicyDark() = capture("onboarding_policy_dark", dark = true) {
        OnboardingScreen(OnboardingState.Policy(), {}, {}, {}, {}, {})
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
    private fun SendSheet(picker: RecipientPicker) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxSize().padding(top = 24.dp)) {
                SendSheetContent(
                    picker = picker,
                    onQueryChange = {},
                    onToggle = {},
                    onToggleGroup = {},
                    onRetryFriends = {},
                    onSend = {},
                )
            }
        }
    }

    private companion object {
        val Now: Instant = Instant.parse("2026-12-05T12:00:00Z")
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
