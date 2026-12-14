package whisp.chat.feature.camera

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.Account
import whisp.chat.core.MediaKind
import whisp.chat.feature.send.RecipientPicker
import whisp.chat.feature.send.SendStatus
import whisp.chat.feature.send.SendTarget

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class CameraReviewTest {
    @get:Rule
    val compose = createComposeRule()

    private fun review(kind: MediaKind, target: SendTarget? = null) {
        compose.setContent {
            CameraScreen(
                stage = CaptureStage.Review(CapturedMedia(File("/capture"), kind)),
                account = Account("me", "Avery", null, "avery"),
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

    @Test
    fun `a wider window behind the send sheet cannot widen the reviewed crop`() {
        var width by mutableStateOf(300.dp)
        var aspect: Float? = null
        compose.setContent {
            Box(Modifier.requiredSize(width, 600.dp)) {
                CameraScreen(
                    stage = CaptureStage.Review(CapturedMedia(File("/photo"), MediaKind.PHOTO)),
                    account = Account("me", "Avery", null, "avery"),
                    target = null,
                    hearth = Hearth(),
                    lens = Lens.Back,
                    flash = FlashMode.Off,
                    availability = CameraAvailability.Ready,
                    shutter = ShutterState.Idle,
                    snackbarHostState = SnackbarHostState(),
                    actions = CameraActions(onCaptionViewport = { aspect = it }),
                    viewfinder = { FakeViewfinder() },
                    reviewMedia = { FakeViewfinder() },
                )
            }
        }
        compose.runOnIdle { assertEquals(0.5f, aspect) }
        compose.onNodeWithText("Send to").performClick()
        compose.runOnIdle { width = 450.dp }
        compose.runOnIdle { assertEquals(0.5f, aspect) }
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

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun `the send button shows the whole name of a group too long for one line`() {
        // "Send to climbing crew" used to break after "to", and its one line showed only "Send to".
        review(MediaKind.PHOTO, SendTarget.Group("g1", "climbing crew"))

        val label = compose.onNodeWithText("Send to climbing crew", useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        label.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)

        val layout = layouts.single()
        assertEquals(false, layout.didOverflowHeight)
        assertEquals(layout.layoutInput.text.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
    }

    @Test
    fun `a capture taken while the sent check shows does not reopen the sheet stuck on that check`() {
        // The confirm effect was cancelled by the new review before it reset: the sheet
        // came back for the next capture showing "Sent", and could not be dismissed.
        var stage: CaptureStage by mutableStateOf(
            CaptureStage.Review(CapturedMedia(File("/one"), MediaKind.PHOTO), picker = RecipientPicker(send = SendStatus.Enqueueing)),
        )
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CameraScreen(
                stage = stage,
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
                initialSheetOpen = true,
            )
        }
        compose.mainClock.advanceTimeBy(500)

        stage = CaptureStage.Viewfinder
        compose.mainClock.advanceTimeBy(200)
        stage = CaptureStage.Review(CapturedMedia(File("/two"), MediaKind.PHOTO))
        compose.mainClock.advanceTimeBy(3_000)

        val sent = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Sent")
        assertEquals(0, compose.onAllNodes(sent, useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}
