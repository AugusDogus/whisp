package whisp.chat.feature.camera

import android.app.Application
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.Account
import whisp.chat.core.MediaKind

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class CameraReviewTest {
    @get:Rule
    val compose = createComposeRule()

    private fun review(kind: MediaKind) {
        compose.setContent {
            CameraScreen(
                stage = CaptureStage.Review(CapturedMedia(File("/capture"), kind)),
                account = Account("me", "Avery", null, "avery"),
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
    }

    @Test
    fun `discard button names a photo when reviewing a photo`() {
        review(MediaKind.PHOTO)
        compose.onNodeWithContentDescription("Discard photo").assertExists()
    }

    @Test
    fun `discard button names a video when reviewing a video`() {
        review(MediaKind.VIDEO)
        compose.onNodeWithContentDescription("Discard video").assertExists()
    }
}
