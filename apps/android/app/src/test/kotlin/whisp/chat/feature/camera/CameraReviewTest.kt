package whisp.chat.feature.camera

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
import whisp.chat.feature.send.SendSheetThumbnailSize
import whisp.chat.feature.send.SendStatus
import whisp.chat.feature.send.SendTarget

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class CameraReviewTest {
    @get:Rule
    val compose = createComposeRule()

    private fun review(
        kind: MediaKind,
        target: SendTarget? = null,
        onSend: () -> Unit = {},
        onClearTarget: () -> Unit = {},
        markup: () -> Markup = { Markup() },
        onMarkup: (Markup) -> Unit = {},
    ) {
        compose.setContent {
            CameraScreen(
                stage = CaptureStage.Review(CapturedMedia(File("/capture"), kind), markup = markup()),
                account = Account("me", "Avery", null, "avery"),
                target = target,
                hearth = Hearth(),
                lens = Lens.Back,
                flash = FlashMode.Off,
                availability = CameraAvailability.Ready,
                shutter = ShutterState.Idle,
                snackbarHostState = SnackbarHostState(),
                actions = CameraActions(onSend = onSend, onClearTarget = onClearTarget, onMarkup = { _, edit -> onMarkup(edit) }),
                viewfinder = { FakeViewfinder() },
                reviewMedia = { FakeViewfinder() },
            )
        }
    }

    private fun canvas() = compose.onNodeWithContentDescription("Drawing canvas", substring = true)

    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun arcCanReverseMidFoldWithoutMovingSendOrTheRecipient() {
        review(MediaKind.PHOTO, SendTarget.Friend("u-maya", "Maya Chen"))
        val send = compose.onNodeWithContentDescription("Send to Maya Chen")
        val recipient = compose.onNodeWithText("Maya Chen")
        val original = send.fetchSemanticsNode().boundsInRoot
        val openY = recipient.fetchSemanticsNode().boundsInRoot.center.y
        val caption = compose.onNodeWithContentDescription("Add caption")
        val openCaption = caption.fetchSemanticsNode().boundsInRoot.center
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithContentDescription("Collapse tools").performSemanticsAction(SemanticsActions.OnClick)
            repeat(4) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
            }
            assertEquals(original, send.fetchSemanticsNode().boundsInRoot)
            val folding = caption.fetchSemanticsNode().boundsInRoot.center
            assertTrue(folding.x > openCaption.x && folding.x < original.center.x)
            assertTrue(folding.y < openCaption.y)
            compose.onNodeWithContentDescription("Expand tools").performSemanticsAction(SemanticsActions.OnClick)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.onNodeWithContentDescription("Draw").assertExists()
        assertEquals(openCaption, caption.fetchSemanticsNode().boundsInRoot.center)
        assertEquals(openY, recipient.fetchSemanticsNode().boundsInRoot.center.y, 1f)
        compose.onNodeWithContentDescription("Collapse tools").performClick()
        compose.onNodeWithContentDescription("Draw").assertDoesNotExist()
        assertEquals(original, send.fetchSemanticsNode().boundsInRoot)
        assertEquals(openY, recipient.fetchSemanticsNode().boundsInRoot.center.y, 1f)
        assertTrue(openY < compose.onRoot().fetchSemanticsNode().boundsInRoot.center.y)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun shortRecipientFitsItsContentsAndKeepsTheClearButton() {
        review(MediaKind.PHOTO, SendTarget.Friend("u-maya", "Maya"))
        val choose = compose.onNodeWithText("Maya").fetchSemanticsNode().boundsInRoot
        val name = compose.onNodeWithText("Maya", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val clear = compose.onNodeWithContentDescription("Stop sending to them").fetchSemanticsNode().boundsInRoot
        with(compose.density) {
            // Avatar and chevron plus their spacing, with no extra space around a short name.
            assertEquals(70.dp.toPx(), choose.width - name.width, 2f)
            assertEquals(48.dp.toPx(), clear.width, 1f)
            assertEquals(48.dp.toPx(), clear.height, 1f)
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun longRecipientStaysCappedAndClearable() {
        val name = "A very long group name that needs more than one line"
        var cleared = false
        review(MediaKind.VIDEO, SendTarget.Group("group", name), onClearTarget = { cleared = true })
        val choose = compose.onNodeWithText(name).fetchSemanticsNode().boundsInRoot
        val clear = compose.onNodeWithContentDescription("Stop sending to them")
        val bounds = clear.fetchSemanticsNode().boundsInRoot
        with(compose.density) {
            assertTrue(bounds.right - choose.left <= 264.dp.toPx() + 1f)
            assertEquals(48.dp.toPx(), bounds.width, 1f)
        }
        clear.performClick()
        compose.runOnIdle { assertTrue(cleared) }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun nameOpensChooserWithoutSendingOrClearing() {
        review(MediaKind.PHOTO, SendTarget.Friend("u-maya", "Maya Chen"),
            onSend = { error("Unexpected send") }, onClearTarget = { error("Unexpected clear") })
        compose.onNodeWithText("Maya Chen").performClick()
        compose.onNodeWithText("Send to").assertExists()
    }

    @Test
    @Config(qualifiers = "w960dp-h600dp-land")
    fun wideReviewFitsOneRowAndSeparateClearAction() {
        var cleared = false
        review(MediaKind.PHOTO, SendTarget.Friend("u-maya", "Maya Chen"),
            onSend = { error("Unexpected send") }, onClearTarget = { cleared = true })
        val send = compose.onNodeWithContentDescription("Send to Maya Chen").fetchSemanticsNode().boundsInRoot
        val recipient = compose.onNodeWithText("Maya Chen").fetchSemanticsNode().boundsInRoot
        val tools = compose.onNodeWithContentDescription("Draw").fetchSemanticsNode().boundsInRoot
        assertTrue(tools.right < recipient.left && recipient.right < send.left)
        assertEquals(send.center.y, tools.center.y, 1f)
        assertEquals(send.center.y, recipient.center.y, 1f)
        compose.onNodeWithContentDescription("Stop sending to them").performClick()
        compose.runOnIdle { assertTrue(cleared) }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun reviewControlGeometry() {
        review(MediaKind.PHOTO)
        fun bounds(label: String) = compose.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot
        val toggle = bounds("Collapse tools")
        val send = bounds("Send to")
        assertEquals(toggle.width, toggle.height, 1f)
        assertEquals(send.width, send.height, 1f)
        val tools = listOf("Add caption", "Draw", "Collapse tools", "Emotes", "Save to your photos").map { bounds(it) }
        with(compose.density) {
            assertEquals(82.dp.toPx(), send.center.y - toggle.center.y, 1.5f)
            assertEquals(216.dp.toPx(), tools.last().center.x - tools.first().center.x, 1.5f)
            assertEquals(36.dp.toPx(), tools.first().center.y - toggle.center.y, 1.5f)
            assertEquals(tools.first().center.y, tools.last().center.y, 1f)
        }
        tools.forEach { tool ->
            assertTrue(tool.center.y < send.center.y)
            assertTrue(!tool.overlaps(send))
        }
        tools.zipWithNext().forEach { (left, right) ->
            assertTrue(left.center.x < right.center.x)
            assertTrue((right.center - left.center).getDistance() >= left.width)
        }
        assertEquals(send.center.x, (tools.first().center.x + tools.last().center.x) / 2, 1f)
        assertTrue(toggle.center.y < tools[1].center.y && toggle.center.y < tools[3].center.y)
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val screenCenter = screen.center.x
        assertEquals(screenCenter, toggle.center.x, 1f)
        assertEquals(screenCenter, send.center.x, 1f)
        assertTrue(screen.bottom - send.bottom >= with(compose.density) { 60.dp.toPx() } - 1)
        compose.onRoot().performTouchInput { click(toggle.center) }
        compose.onNodeWithContentDescription("Draw").assertDoesNotExist()
        val edit = bounds("Expand tools")
        val closedSend = bounds("Send to")
        assertEquals(toggle.center.x, edit.center.x, 1f)
        assertEquals(with(compose.density) { 10.dp.toPx() }, edit.center.y - toggle.center.y, 1.5f)
        assertTrue(edit.contains(toggle.center))
        assertTrue(edit.width > edit.height)
        assertTrue(edit.bottom < closedSend.top)
        assertEquals(send, closedSend)
        compose.onRoot().performTouchInput { click(toggle.center) }
        compose.onNodeWithContentDescription("Draw").assertExists()
        assertEquals(send, bounds("Send to"))
    }

    @Test
    fun drawEraseUndoAndFinishRestoreReviewWithArtworkIntact() {
        var drawing by mutableStateOf(Markup())
        review(MediaKind.PHOTO, markup = { drawing }, onMarkup = { drawing = it })
        val send = compose.onNodeWithContentDescription("Send to").fetchSemanticsNode().boundsInRoot.center
        val slots = listOf("Add caption", "Draw", "Collapse tools", "Emotes", "Save to your photos").map {
            compose.onNodeWithContentDescription(it).fetchSemanticsNode().boundsInRoot.center
        }
        compose.onNodeWithContentDescription("Draw").performClick()
        compose.onNodeWithContentDescription("Emotes").assertDoesNotExist()
        compose.onNodeWithContentDescription("Add caption").assertDoesNotExist()
        compose.onNodeWithContentDescription("Save to your photos").assertDoesNotExist()
        fun brush() = compose.onNodeWithContentDescription("Drawing tool", substring = true)
        fun color() = compose.onNodeWithContentDescription("Drawing color", substring = true)
        val done = compose.onNodeWithContentDescription("Done")
        assertTrue((done.fetchSemanticsNode().boundsInRoot.center - send).getDistance() < 2f)
        val eraser = compose.onNodeWithContentDescription("Erase strokes")
        listOf(compose.onNodeWithContentDescription("Undo"), compose.onNodeWithContentDescription("Redo"),
            brush(), color(), eraser).forEachIndexed { index, control ->
            val center = control.fetchSemanticsNode().boundsInRoot.center
            assertTrue("Slot $index moved from ${slots[index]} to $center", (center - slots[index]).getDistance() < 2f)
        }
        compose.onNodeWithContentDescription("Red").assertDoesNotExist()
        compose.onNodeWithContentDescription("Arrow").assertDoesNotExist()
        brush().performClick()
        compose.onNodeWithContentDescription("Arrow").assertExists()
        color().performClick()
        compose.onNodeWithContentDescription("Arrow").assertDoesNotExist()
        compose.onNodeWithContentDescription("Red").performClick()
        compose.onNodeWithContentDescription("Red").assertDoesNotExist()
        brush().performClick()
        compose.onNodeWithContentDescription("Stroke width, Thick").performClick()
        brush().performClick()
        compose.onNodeWithContentDescription("Arrow").performClick()
        eraser.performClick()
        eraser.performClick()
        canvas().performTouchInput { swipe(center - Offset(100f, 0f), center + Offset(100f, 0f)) }
        compose.runOnIdle {
            assertEquals(InkBrush(InkTool.Arrow, Color(0xFFFF453A), InkWidth.Thick), drawing.marks.filterIsInstance<Ink>().single().brush)
        }
        eraser.performClick()
        canvas().performTouchInput { swipe(center - Offset(0f, 100f), center + Offset(0f, 100f)) }
        compose.runOnIdle { assertEquals(emptyList<Mark>(), drawing.marks) }
        compose.onNodeWithContentDescription("Undo").performClick()
        done.performClick()
        compose.onNodeWithContentDescription("Save to your photos").assertExists()
        canvas().assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, drawing.marks.size) }
    }

    @Test
    fun sendThumbnailCropsTheEditedFrameRatherThanShowingTheRawPhoto() {
        val stroke = Ink(InkBrush(width = InkWidth.Thick), listOf(Offset(0.2f, 0.4f), Offset(0.8f, 0.4f)))
        val review = CaptureStage.Review(
            CapturedMedia(File("/photo"), MediaKind.PHOTO),
            captions = Captions(viewportAspect = 0.5f),
            markup = Markup(listOf(stroke)),
        )
        compose.setContent {
            Box(Modifier.requiredSize(SendSheetThumbnailSize).testTag("tile")) {
                ReviewThumbnail(review) { Box(Modifier.fillMaxSize().background(Color.Black)) }
            }
        }
        val tile = compose.onNodeWithTag("tile").captureToImage().toPixelMap()
        // 40% down the portrait lies 30% down its central square.
        assertTrue(tile[tile.width / 2, (tile.height * 0.3f).toInt()].red > 0.8f)
        assertTrue(tile[tile.width / 2, (tile.height * 0.4f).toInt()].red < 0.2f)
    }

    @Test
    fun pinchDoesNotLeaveAStrayStroke() {
        var drawing by mutableStateOf(Markup())
        review(MediaKind.VIDEO, markup = { drawing }, onMarkup = { drawing = it })
        compose.onNodeWithContentDescription("Draw").performClick()
        canvas().performTouchInput {
            down(0, center - Offset(50f, 0f))
            down(1, center + Offset(50f, 0f))
            moveTo(0, center - Offset(120f, 0f))
            moveTo(1, center + Offset(120f, 0f))
            up(1)
            up(0)
        }
        compose.onNodeWithContentDescription("Reset zoom").assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptyList<Mark>(), drawing.marks) }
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
        val save = compose.onNodeWithContentDescription("Save to your photos").fetchSemanticsNode().boundsInRoot
        val send = compose.onNodeWithContentDescription("Send to")
        assertTrue(save.left > send.fetchSemanticsNode().boundsInRoot.right)
        send.performClick()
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
