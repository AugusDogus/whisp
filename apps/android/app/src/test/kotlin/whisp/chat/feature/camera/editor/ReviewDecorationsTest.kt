package whisp.chat.feature.camera.editor

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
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
import whisp.chat.feature.camera.CameraActions
import whisp.chat.feature.camera.CameraAvailability
import whisp.chat.feature.camera.CameraScreen
import whisp.chat.feature.camera.Caption
import whisp.chat.feature.camera.CaptionActions
import whisp.chat.feature.camera.Captions
import whisp.chat.feature.camera.CapturedMedia
import whisp.chat.feature.camera.CaptureStage
import whisp.chat.feature.camera.FakeViewfinder
import whisp.chat.feature.camera.FlashMode
import whisp.chat.feature.camera.Hearth
import whisp.chat.feature.camera.Ink
import whisp.chat.feature.camera.InkBrush
import whisp.chat.feature.camera.InkTool
import whisp.chat.feature.camera.Lens
import whisp.chat.feature.camera.Markup
import whisp.chat.feature.camera.ShutterState
import whisp.chat.media.ReviewOverlay
import whisp.chat.media.VideoSize
import java.io.File

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class ReviewDecorationsTest {
    @get:Rule val compose = createComposeRule()

    private var snaps = 0
    private val haptics = object : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            if (hapticFeedbackType == HapticFeedbackType.GestureThresholdActivate) snaps++
        }
    }

    private fun review(
        kind: MediaKind,
        markup: () -> Markup = { Markup() },
        onMarkup: (Markup) -> Unit = {},
        captions: () -> Captions = { Captions() },
        captionActions: CaptionActions = CaptionActions(),
    ) {
        compose.setContent {
            CompositionLocalProvider(LocalHapticFeedback provides haptics) {
                CameraScreen(
                    stage = CaptureStage.Review(CapturedMedia(File("/capture"), kind), markup = markup(), captions = captions()),
                    account = Account("me", "Avery", null, "avery"),
                    target = null,
                    hearth = Hearth(),
                    lens = Lens.Back,
                    flash = FlashMode.Off,
                    availability = CameraAvailability.Ready,
                    shutter = ShutterState.Idle,
                    snackbarHostState = SnackbarHostState(),
                    actions = CameraActions(onMarkup = { _, edit -> onMarkup(edit) }, captions = captionActions),
                    viewfinder = { FakeViewfinder() },
                    reviewMedia = { FakeViewfinder() },
                )
            }
        }
    }

    private fun pinchCenter(radius: Float = 12f) = compose.onRoot().performTouchInput {
        down(0, center - Offset(radius, 0f))
        down(1, center + Offset(radius, 0f))
        moveTo(0, center - Offset(1.8f * radius, 0f))
        moveTo(1, center + Offset(1.8f * radius, 0f))
        up(1)
        up(0)
    }

    @Test
    fun oneTextEditorAddsDraggableResizableTextAndKeepsTheTextWhenChangingStyle() {
        var text by mutableStateOf(Captions())
        review(
            MediaKind.PHOTO,
            captions = { text },
            captionActions = CaptionActions(
                onAdd = { text = text.add(0.5f) },
                onEdit = { text = text.edit(it) },
                onText = { id, value -> text = text.setText(id, value) },
                onStyle = { id, style -> text = text.style(id, style) },
                onDone = { text = text.finishEditing() },
            ),
        )
        fun centerOf(label: String) = compose.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot.center
        val send = centerOf("Send to")
        val slots = listOf("Add caption", "Draw", "Collapse tools", "Emotes", "Save to your photos").map(::centerOf)
        compose.onNodeWithContentDescription("Add caption").performClick()
        listOf("Caption", "Bold", "Serif", "Mono", "Text color").forEachIndexed { index, label ->
            assertTrue((centerOf(label) - slots[index]).getDistance() < 2f)
        }
        compose.onNode(hasSetTextAction()).performTextInput("Hello")
        compose.onNodeWithContentDescription("Serif").performClick()
        compose.onNodeWithContentDescription("Text color").performClick()
        compose.onNodeWithContentDescription("Red").performClick()
        compose.onNodeWithContentDescription("Caption").performClick()
        compose.onNodeWithContentDescription("Serif").performClick()
        assertTrue((centerOf("Done editing caption") - send).getDistance() < 2f)
        compose.onNodeWithContentDescription("Done editing caption").performClick()
        pinchCenter()
        compose.onRoot().performTouchInput { swipe(center, center - Offset(0f, 100f)) }
        compose.runOnIdle {
            val caption = text.items.single()
            assertEquals("Hello", caption.text)
            val style = requireNotNull(caption.style as? LetterStyle)
            assertEquals(Lettering.Serif, style.face)
            assertEquals(Color(0xFFFF453A), style.color)
            assertTrue(style.anchor.scale > 1.5f)
            assertTrue(style.anchor.center.y < 0.5f)
            assertEquals(style.anchor.center.y, caption.position)
        }
        compose.onRoot().performTouchInput { click(center - Offset(0f, 100f)) }
        compose.runOnIdle { assertEquals(1, text.editingId) }
        compose.onNodeWithContentDescription("Remove text").performClick()
        compose.runOnIdle { assertEquals(emptyList<Caption>(), text.items) }
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp") // Keep the lower end of the word clear of the toolbar.
    fun textTwistsWithAPinchAndKeepsItsAngleThroughEditingAndExport() {
        var captions by mutableStateOf(Captions(items = listOf(Caption(1, "MMMMMM", 0.5f, LetterStyle()))))
        review(
            MediaKind.PHOTO,
            captions = { captions },
            captionActions = CaptionActions(
                onStyle = { id, style -> captions = captions.style(id, style) },
                onEdit = { captions = captions.edit(it) },
                onText = { id, text -> captions = captions.setText(id, text) },
                onDone = { captions = captions.finishEditing() },
            ),
        )
        compose.onRoot().performTouchInput {
            down(0, center - Offset(32f, 0f))
            down(1, center + Offset(32f, 0f))
            moveTo(0, center - Offset(0f, 40f))
            moveTo(1, center + Offset(0f, 40f))
            up(0)
            up(1)
        }
        compose.runOnIdle {
            val style = requireNotNull(captions.items.single().style as? LetterStyle)
            assertEquals(90f, style.anchor.degrees, 0.01f)
            assertEquals(1.25f, style.anchor.scale, 0.01f)
            val prepared = style.prepare("MMMMMM", Size(400f, 800f))
            assertTrue(prepared.touches(Offset(200f, 470f)))
            assertTrue(!prepared.touches(Offset(270f, 400f)))
        }
        compose.onRoot().performTouchInput { click(center + Offset(0f, width * 0.15f)) }
        compose.runOnIdle { assertEquals(1, captions.editingId) }
        compose.onNode(hasSetTextAction()).performTextInput("M")
        compose.onNodeWithContentDescription("Done editing caption").performClick()
        compose.runOnIdle {
            assertEquals("MMMMMMM", captions.items.single().text)
            val overlay = ReviewOverlay(captions, emptyList())
            val photo = Bitmap.createBitmap(400, 800, Bitmap.Config.ARGB_8888)
            overlay.drawOn(photo)
            val clip = requireNotNull(overlay.videoFrame(VideoSize(400, 800)))
            for (frame in listOf(photo, clip)) {
                assertTrue((460..500).any { y -> android.graphics.Color.red(frame.getPixel(200, y)) > 200 })
                assertEquals(0, frame.getPixel(270, 400))
            }
        }
    }

    @Test
    fun pinchTargetsTextAtMidpointEvenWhenFirstFingerLandsOnEmote() {
        val image = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        val emote = BitmapEmote(Emote(image), Anchor(Offset(0.25f, 0.5f)))
        val artwork = Markup(listOf(emote))
        var text by mutableStateOf(Captions(items = listOf(Caption(1, "Mint", 0.5f, LetterStyle()))))
        review(
            MediaKind.PHOTO,
            markup = { artwork },
            onMarkup = { error("The pinch should leave the emote alone") },
            captions = { text },
            captionActions = CaptionActions(onStyle = { id, style -> text = text.style(id, style) }),
        )
        pinchCenter(radius = compose.onRoot().fetchSemanticsNode().size.width / 4f)
        compose.runOnIdle {
            val style = requireNotNull(text.items.single().style as? LetterStyle)
            assertTrue(style.anchor.scale > 1.5f)
        }
    }

    @Test
    fun pickedBitmapCanBePinchedAndRemovedFromReview() {
        val image = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888)
        image.eraseColor(android.graphics.Color.BLUE)
        var artwork by mutableStateOf(Markup(listOf(BitmapEmote(Emote(image)))))
        review(MediaKind.VIDEO, markup = { artwork }, onMarkup = { artwork = it })
        // The emote sits between the two fingers. Neither has to start on it.
        pinchCenter(radius = 80f)
        compose.runOnIdle {
            assertTrue(artwork.marks.filterIsInstance<BitmapEmote>().single().anchor.scale > 1.5f)
        }
        compose.onRoot().performTouchInput { click(center) }
        compose.onNodeWithText("Remove emote").performClick()
        compose.runOnIdle { assertTrue(artwork.marks.isEmpty()) }
    }

    @Test
    fun draggingToSendSnapsAndDeletesJustTheGrabbedEmoteInOneEdit() {
        val image = Emote(Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888))
        val other = BitmapEmote(image, Anchor(Offset(0.2f, 0.2f)))
        val original = Markup(listOf(other, BitmapEmote(image)))
        var artwork by mutableStateOf(original)
        review(MediaKind.PHOTO, markup = { artwork }, onMarkup = { artwork = it })
        val send = compose.onNodeWithContentDescription("Send to")
        val trash = compose.onNodeWithContentDescription("Release to remove emote")
        val destination = send.fetchSemanticsNode().boundsInRoot.center
        val root = compose.onRoot()
        trash.assertDoesNotExist()
        root.performTouchInput { down(center); moveTo(destination + Offset(10f, 0f)); moveTo(destination) }
        trash.assertExists()
        send.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(original, artwork)
            assertEquals(1, snaps)
        }
        root.performTouchInput { moveTo(center) }
        trash.assertDoesNotExist()
        compose.onNodeWithContentDescription("Drag here to remove emote").assertExists()
        root.performTouchInput { moveTo(destination); up() }
        send.assertExists()
        trash.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(2, snaps)
            assertEquals(listOf(other), artwork.marks)
            assertEquals(original.marks, artwork.undo().marks)
        }
    }

    @Test
    fun cancellingOrPinchingOutOfTrashKeepsTheEmote() {
        val image = Emote(Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888))
        val original = Markup(listOf(BitmapEmote(image)))
        var artwork by mutableStateOf(original)
        review(MediaKind.VIDEO, markup = { artwork }, onMarkup = { artwork = it })
        val send = compose.onNodeWithContentDescription("Send to")
        val destination = send.fetchSemanticsNode().boundsInRoot.center
        val root = compose.onRoot()
        root.performTouchInput { down(center); moveTo(destination) }
        compose.onNodeWithContentDescription("Release to remove emote").assertExists()
        root.performTouchInput { cancel() }
        send.assertExists()
        compose.runOnIdle { assertEquals(original, artwork) }
        root.performTouchInput { down(0, center); moveTo(0, destination) }
        compose.onNodeWithContentDescription("Release to remove emote").assertExists()
        root.performTouchInput { down(1, destination + Offset(30f, 0f)) }
        send.assertExists()
        root.performTouchInput { up(1); up(0) }
        compose.runOnIdle { assertEquals(1, artwork.marks.size) }
    }

    @Test
    fun eitherFingerCanKeepDraggingAfterAPinchAndEnterTrash() {
        val image = Emote(Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888))
        val original = Markup(listOf(BitmapEmote(image)))
        var artwork by mutableStateOf(original)
        review(MediaKind.PHOTO, markup = { artwork }, onMarkup = { artwork = it })
        val send = compose.onNodeWithContentDescription("Send to")
        val destination = send.fetchSemanticsNode().boundsInRoot.center
        val root = compose.onRoot()
        root.performTouchInput {
            down(0, center - Offset(40f, 0f))
            down(1, center + Offset(40f, 0f))
            moveTo(0, center - Offset(80f, 0f))
            moveTo(1, center + Offset(80f, 0f))
            up(0)
            moveTo(1, center + Offset(80f, -90f))
            up(1)
        }
        compose.runOnIdle {
            val placed = (artwork.marks.single() as BitmapEmote).anchor
            assertEquals(2f, placed.scale, 0.01f)
            assertEquals(0.5f, placed.center.x, 0.01f)
            assertTrue(placed.center.y < 0.4f)
            assertEquals(original.marks, artwork.undo().marks)
        }
        root.performTouchInput {
            down(0, center - Offset(10f, 90f))
            down(1, center + Offset(10f, -90f))
            moveTo(1, center + Offset(20f, -90f))
            up(1)
            moveTo(0, destination)
        }
        compose.onNodeWithContentDescription("Release to remove emote").assertExists()
        root.performTouchInput { up(0) }
        compose.runOnIdle { assertTrue(artwork.marks.isEmpty()) }
    }

    @Test
    fun twistingWhileResizingRotatesTheHitAreaPhotoAndVideoTogether() {
        val bitmap = Bitmap.createBitmap(80, 20, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.BLUE)
        val original = Markup(listOf(BitmapEmote(Emote(bitmap))))
        var artwork by mutableStateOf(original)
        review(MediaKind.PHOTO, markup = { artwork }, onMarkup = { artwork = it })
        compose.onRoot().performTouchInput {
            down(0, center - Offset(32f, 0f))
            down(1, center + Offset(32f, 0f))
            moveTo(0, center - Offset(0f, 48f))
            moveTo(1, center + Offset(0f, 48f))
            up(1)
            up(0)
        }
        compose.runOnIdle {
            val emote = artwork.marks.single() as BitmapEmote
            assertEquals(1.5f, emote.anchor.scale, 0.01f)
            assertEquals(90f, emote.anchor.degrees, 0.01f)
            val prepared = emote.prepare(Size(400f, 800f))
            assertTrue(prepared.touches(Offset(200f, 458f)))
            assertTrue(!prepared.touches(Offset(258f, 400f)))
            assertTrue(requireNotNull(prepared.bounds).contains(200f, 458f))
            val overlay = ReviewOverlay(Captions(), artwork.marks)
            val photo = Bitmap.createBitmap(400, 800, Bitmap.Config.ARGB_8888)
            overlay.drawOn(photo)
            val clip = requireNotNull(overlay.videoFrame(VideoSize(400, 800)))
            for (frame in listOf(photo, clip)) {
                assertEquals(android.graphics.Color.BLUE, frame.getPixel(200, 458))
                assertEquals(0, frame.getPixel(258, 400))
            }
            assertEquals(original.marks, artwork.undo().marks)
        }
    }

    @Test
    fun edgeDragCropsEmoteInBothExportsAndCanBeDraggedBack() {
        val bitmap = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.BLUE)
        var artwork by mutableStateOf(Markup(listOf(BitmapEmote(Emote(bitmap)))))
        review(MediaKind.VIDEO, markup = { artwork }, onMarkup = { artwork = it })
        compose.onRoot().performTouchInput { swipe(center, Offset(1f, center.y)) }
        compose.runOnIdle {
            val overlay = ReviewOverlay(Captions(), artwork.marks)
            val photo = Bitmap.createBitmap(400, 800, Bitmap.Config.ARGB_8888)
            overlay.drawOn(photo)
            val clip = requireNotNull(overlay.videoFrame(VideoSize(400, 800)))
            for (frame in listOf(photo, clip)) {
                assertEquals(android.graphics.Color.BLUE, frame.getPixel(10, 400))
                assertEquals(0, frame.getPixel(70, 400))
            }
        }
        compose.onRoot().performTouchInput { swipe(Offset(1f, center.y), center) }
        compose.runOnIdle {
            assertEquals(0.5f, (artwork.marks.single() as BitmapEmote).anchor.center.x, 0.01f)
        }
    }

    @Test
    fun tiltedEmoteKeepsAReachableGripInTheCorner() {
        val mark = BitmapEmote(Emote(Bitmap.createBitmap(80, 16, Bitmap.Config.ARGB_8888)))
        val size = Size(400f, 800f)
        val corner = mark.moved(Offset(-2f, -2f), 1f, size, rotation = -45f)
        val tilted = mark.copy(anchor = corner)
        assertTrue(tilted.prepare(size).touches(Offset(1f, 1f)))
        val moved = tilted.moved(Offset(0.5f, 0.5f), 1f, size)
        assertEquals(-45f, moved.degrees, 0.01f)
    }

    @Test
    fun anEmoteCanCrossBothEdgesAndStayReachableAfterRotation() {
        val image = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        val emote = BitmapEmote(Emote(image))
        val portrait = Size(400f, 800f)
        val corner = emote.moved(Offset(-2f, -2f), 2f, portrait)
        assertTrue(corner.center.x < 0 && corner.center.y < 0)
        val placed = emote.copy(anchor = corner)
        assertTrue(placed.prepare(portrait).touches(Offset(5f, 5f)))
        assertTrue(placed.prepare(Size(800f, 400f)).touches(Offset(5f, 5f)))
        assertTrue(placed.moved(Offset(0.5f, 0.5f), 1f, portrait).center.x > 0f)
    }

    @Test
    fun styledTextAnchorStaysInTheCanvasAndScaleIsBounded() {
        val moved = Anchor().transformed(Offset(-0.1f, 0.2f), 2f)
        assertEquals(Offset(0.4f, 0.7f), moved.center)
        assertEquals(2f, moved.scale)
        assertEquals(Anchor(Offset(1f, 0f), 4f), moved.transformed(Offset(3f, -4f), 5f))
        assertEquals(0.3f, moved.transformed(Offset.Zero, 0.01f).scale)
    }

    @Test
    fun animationKeepsUnevenDelaysAndLoopsInTheVideoOverlay() {
        // One black pixel for 200 ms, then white for 400 ms.
        val bytes = java.util.Base64.getDecoder().decode(
            "R0lGODlhAQABAIAAAAAAAP///yH5BAAUAAAALAAAAAABAAEAAAICRAEAIfkEACgAAAAsAAAAAAEAAQAAAgJMAQA7",
        )
        val emote = requireNotNull(Emote.decode(bytes, animated = true))
        assertEquals(600L, emote.durationMs)
        assertEquals(150L, emote.remainingMs(50))
        assertEquals(400L, emote.remainingMs(800))
        val mark = BitmapEmote(emote, Anchor(Offset(0.5f, 0.25f)))
        val overlay = ReviewOverlay(Captions(), listOf(mark))
        val bitmap = requireNotNull(overlay.videoFrame(VideoSize(100, 200)))
        val paint = overlay.animator(bitmap)
        for (time in listOf(0L, 199L, 200L, 599L, 600L, 1200L, 350L)) {
            paint(time)
            val expected = if (time % 600 < 200) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            assertEquals(expected, bitmap.getPixel(50, 50))
            assertEquals(0, bitmap.getPixel(50, 150))
        }
        assertEquals(null, Emote.decode(bytes.copyOf(10), animated = true))
    }

    @Test
    fun stillMarksBetweenAnimatedEmotesHoldOnlyTheirOwnPixels() {
        val bytes = java.util.Base64.getDecoder().decode(
            "R0lGODlhAQABAIAAAAAAAP///yH5BAAUAAAALAAAAAABAAEAAAICRAEAIfkEACgAAAAsAAAAAAEAAQAAAgJMAQA7",
        )
        val emote = requireNotNull(Emote.decode(bytes, animated = true))
        val highlighter = InkBrush(InkTool.Highlighter, Color.Red)
        // Six animated emotes, each followed by a short stroke that overlaps it.
        val marks = (0 until 6).flatMap { index ->
            val y = 0.1f + index * 0.15f
            listOf(
                BitmapEmote(emote, Anchor(Offset(0.5f, y), scale = 0.5f)),
                Ink(highlighter, listOf(Offset(0.4f, y), Offset(0.6f, y))),
            )
        }
        val overlay = ReviewOverlay(Captions(), marks)
        val size = VideoSize(360, 720)
        val animated = requireNotNull(overlay.videoFrame(size))
        val paint = overlay.animator(animated)
        paint(0L)
        assertTrue(
            "${overlay.staticLayerPixels} layer pixels",
            overlay.staticLayerPixels < size.width.toLong() * size.height / 4,
        )
        // In stacking order and place: the same frame as drawing every mark in place, up to
        // the rounding of compositing a translucent layer instead of drawing it directly.
        val reference = requireNotNull(overlay.videoFrame(size))
        var worst = 0
        var inked = 0
        for (y in 0 until size.height) for (x in 0 until size.width) {
            val a = animated.getPixel(x, y)
            val b = reference.getPixel(x, y)
            if (b != 0) inked++
            for (shift in intArrayOf(0, 8, 16, 24)) {
                worst = maxOf(worst, kotlin.math.abs((a ushr shift and 0xFF) - (b ushr shift and 0xFF)))
            }
        }
        assertTrue("$inked inked pixels", inked > 1000)
        assertTrue("worst channel difference $worst", worst <= 2)
        overlay.recycleLayers()
        assertEquals(0L, overlay.staticLayerPixels)
    }

    @Test
    fun photoAndVideoOverlaysUseTheSameEmoteAndTextPlacement() {
        val emote = Bitmap.createBitmap(48, 24, Bitmap.Config.ARGB_8888)
        emote.eraseColor(android.graphics.Color.RED)
        val style = LetterStyle(anchor = Anchor(Offset(0.5f, 0.25f)))
        val overlay = ReviewOverlay(
            Captions(items = listOf(Caption(1, "Hello", 0.1f, style))),
            listOf(BitmapEmote(Emote(emote), Anchor(Offset(0.25f, 0.75f), scale = 2f))),
        )
        val photo = Bitmap.createBitmap(400, 800, Bitmap.Config.ARGB_8888)
        overlay.drawOn(photo)
        val clip = requireNotNull(overlay.videoFrame(VideoSize(200, 400)))
        for (frame in listOf(photo, clip)) {
            val x = frame.width / 4
            val y = frame.height * 3 / 4
            assertEquals(android.graphics.Color.RED, frame.getPixel(x, y))
            assertEquals(android.graphics.Color.RED, frame.getPixel(x + frame.width / 5, y))
            assertEquals(0, frame.getPixel(x, y + frame.width / 5))
            val row = frame.height / 4
            assertTrue((0 until frame.width).any { col -> android.graphics.Color.blue(frame.getPixel(col, row)) > 200 })
        }
    }
}
