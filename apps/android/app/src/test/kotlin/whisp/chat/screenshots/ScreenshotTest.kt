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
import whisp.chat.feature.inbox.InboxActions
import whisp.chat.feature.inbox.InboxScreen
import whisp.chat.feature.inbox.InboxUiState
import whisp.chat.feature.send.FriendsState
import whisp.chat.feature.send.RecipientPicker
import whisp.chat.feature.send.SendSheetContent
import whisp.chat.feature.viewer.ViewerScreen
import whisp.chat.feature.viewer.ViewerUiState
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
        compose.setContent { WhispTheme(darkTheme = dark, dynamicColor = false, content = content) }
        compose.onRoot().captureRoboImage("src/test/screenshots/$name.png")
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

    @Test
    fun camera() = capture("camera") {
        CameraScreen(
            stage = CaptureStage.Viewfinder,
            account = Account,
            unreadCount = 3,
            lens = Lens.Back,
            flash = FlashMode.Auto,
            availability = CameraAvailability.Ready,
            capturing = false,
            snackbarHostState = SnackbarHostState(),
            actions = CameraActions(),
            viewfinder = { FakeViewfinder() },
        )
    }

    @Test
    fun cameraReview() = capture("camera_review") {
        CameraScreen(
            stage = CaptureStage.Review(File("/capture.jpg"), RecipientPicker(FriendsState.Loaded(Friends))),
            account = Account,
            unreadCount = 0,
            lens = Lens.Back,
            flash = FlashMode.Off,
            availability = CameraAvailability.Ready,
            capturing = false,
            snackbarHostState = SnackbarHostState(),
            actions = CameraActions(),
            viewfinder = { FakeViewfinder() },
            reviewImage = { FakeViewfinder() },
        )
    }

    @Test
    fun sendSheet() = capture("send_sheet") {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxSize().padding(top = 24.dp)) {
                SendSheetContent(
                    picker = RecipientPicker(FriendsState.Loaded(Friends), selectedIds = listOf("u4", "u1")),
                    onQueryChange = {},
                    onToggle = {},
                    onRetryFriends = {},
                    onSend = {},
                )
            }
        }
    }

    @Test
    fun sendSheetDark() = capture("send_sheet_dark", dark = true) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxSize().padding(top = 24.dp)) {
                SendSheetContent(
                    picker = RecipientPicker(
                        FriendsState.Loaded(Friends),
                        selectedIds = listOf("u2"),
                        send = whisp.chat.feature.send.SendStatus.Failed(UiError.NotAvailableYet),
                    ),
                    onQueryChange = {},
                    onToggle = {},
                    onRetryFriends = {},
                    onSend = {},
                )
            }
        }
    }

    @Test
    fun inbox() = capture("inbox") {
        InboxScreen(Inbox, SnackbarHostState(), InboxActions(), now = Now)
    }

    @Test
    fun inboxDark() = capture("inbox_dark", dark = true) {
        InboxScreen(Inbox, SnackbarHostState(), InboxActions(), now = Now)
    }

    @Test
    fun inboxUnavailable() = capture("inbox_unavailable") {
        InboxScreen(
            InboxUiState(refreshing = false, error = UiError.NotAvailableYet),
            SnackbarHostState(),
            InboxActions(),
            now = Now,
        )
    }

    @Test
    fun viewer() = capture("viewer") {
        ViewerScreen(
            state = ViewerUiState.Showing(OpenedWhisp("d1", "m1", "u1", MediaKind.PHOTO, "/whisp.jpg")),
            senderName = "Avery",
            onDisplayed = {},
            onClose = {},
            onRetry = {},
            image = { _, _ -> FakeViewfinder() },
        )
    }

    @Test
    fun viewerFailed() = capture("viewer_failed") {
        ViewerScreen(ViewerUiState.Failed(UiError.Offline), "Avery", onDisplayed = {}, onClose = {}, onRetry = {})
    }

    private companion object {
        val Now: Instant = Instant.parse("2026-12-05T12:00:00Z")
        val Account = Account("me", "Augie", null, "augie")
        val Friends = listOf(
            Friend("u4", "Riley", null, 41u),
            Friend("u1", "Avery", null, 12u),
            Friend("u2", "Jordan", null, 3u),
            Friend("u3", "Sam", null, 0u),
            Friend("u5", "Morgan", null, 0u),
        )
        val Inbox = InboxUiState(
            inbox = listOf(
                InboxItem("d1", "m1", "u1", "Avery", Now.minusSeconds(120), MediaKind.PHOTO),
                InboxItem("d2", "m2", "u4", "Riley", Now.minusSeconds(3_600), MediaKind.PHOTO),
                InboxItem("d3", "m3", "u2", null, Now.minusSeconds(90_000), null),
            ),
            outbox = listOf(
                OutboxItem("j1", MediaKind.PHOTO, listOf("u1", "u2"), Now, OutboxStatus.Sending(null)),
                OutboxItem("j2", MediaKind.PHOTO, listOf("u3"), Now, OutboxStatus.Blocked("Recipient keys missing")),
                OutboxItem("j3", MediaKind.PHOTO, listOf("u4"), Now, OutboxStatus.Sent),
            ),
            friends = Friends,
            refreshing = false,
        )
    }
}
