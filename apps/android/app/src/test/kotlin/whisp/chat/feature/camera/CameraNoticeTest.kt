package whisp.chat.feature.camera

import android.app.Application
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.Account
import whisp.chat.core.MediaKind
import java.io.File

/** Spec 13.2: camera send notices sit at the top, never at the bottom by the shutter and Send. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp")
class CameraNoticeTest {
    @get:Rule
    val compose = createComposeRule()

    private val hearth = Hearth(count = 2, faces = listOf(HearthFace("u1", "maya", null), HearthFace("u2", "theo", null)))
    private val hearthLabel = "2 new whisps from maya, theo"

    private var shutter: ShutterState by mutableStateOf(ShutterState.Idle)

    private fun camera(stage: CaptureStage, notice: String) {
        val snackbar = SnackbarHostState()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            LaunchedEffect(Unit) { snackbar.showSnackbar(notice) }
            CameraScreen(
                stage = stage,
                account = Account("me", "Avery", null, "avery"),
                target = null,
                hearth = hearth,
                lens = Lens.Back,
                flash = FlashMode.Off,
                availability = CameraAvailability.Ready,
                shutter = shutter,
                snackbarHostState = snackbar,
                actions = CameraActions(),
                viewfinder = { FakeViewfinder() },
                reviewMedia = { FakeViewfinder() },
            )
        }
        compose.mainClock.advanceTimeBy(1_000)
    }

    @Test
    fun `on the viewfinder a notice takes the hearth pill's place at the top leading corner, then gives it back`() {
        camera(CaptureStage.Viewfinder, "Sending to theo")

        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val notice = compose.onNodeWithText("Sending to theo", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("notice at $notice is not at the top", notice.bottom < root.height * 0.2f)
        assertTrue("notice at $notice is not leading", notice.left < root.width * 0.3f)
        assertEquals(0, compose.onAllNodesWithContentDescription(hearthLabel).fetchSemanticsNodes().size)

        compose.mainClock.advanceTimeBy(6_000)
        assertEquals(0, compose.onAllNodesWithText("Sending to theo", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithContentDescription(hearthLabel).fetchSemanticsNodes().size)
    }

    @Test
    fun `in review, where the leading corner is Discard, a notice drops in at the top center`() {
        camera(CaptureStage.Review(CapturedMedia(File("/capture"), MediaKind.PHOTO)), "Saved to Photos")

        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        // The whole capsule (its glyph and words are one node).
        val notice = compose.onNodeWithText("Saved to Photos").fetchSemanticsNode().boundsInRoot
        assertTrue("notice at $notice is not at the top", notice.bottom < root.height * 0.2f)
        assertEquals(root.center.x, notice.center.x, 2f)
    }

    @Test
    fun `a notice raised while recording waits for the timer to leave the top, then gets its full time`() {
        shutter = ShutterState.Recording(0.2f)
        camera(CaptureStage.Viewfinder, "Sending to theo")
        assertEquals(0, compose.onAllNodesWithText("Sending to theo", useUnmergedTree = true).fetchSemanticsNodes().size)

        compose.mainClock.advanceTimeBy(8_000)
        shutter = ShutterState.Idle
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(1, compose.onAllNodesWithText("Sending to theo", useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}
