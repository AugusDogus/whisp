package whisp.chat.dev

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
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

    private fun review(
        kind: MediaKind,
        markup: () -> Markup = { Markup() },
        onMarkup: (Markup) -> Unit = {},
        captions: () -> Captions = { Captions() },
        captionActions: CaptionActions = CaptionActions(),
    ) {
        compose.setContent {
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
        val slots = listOf("Add caption", "Draw", "Collapse tools", "Stickers", "Save to your photos").map(::centerOf)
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
    fun pinchTargetsTextAtMidpointEvenWhenFirstFingerLandsOnSticker() {
        val image = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        val sticker = BitmapSticker(Emote(image), Anchor(Offset(0.25f, 0.5f)))
        val artwork = Markup(listOf(sticker))
        var text by mutableStateOf(Captions(items = listOf(Caption(1, "Mint", 0.5f, LetterStyle()))))
        review(
            MediaKind.PHOTO,
            markup = { artwork },
            onMarkup = { error("The pinch should leave the sticker alone") },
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
        var artwork by mutableStateOf(Markup(listOf(BitmapSticker(Emote(image)))))
        review(MediaKind.VIDEO, markup = { artwork }, onMarkup = { artwork = it })
        // The sticker sits between the two fingers. Neither has to start on it.
        pinchCenter(radius = 80f)
        compose.runOnIdle {
            assertTrue(artwork.marks.filterIsInstance<BitmapSticker>().single().anchor.scale > 1.5f)
        }
        compose.onRoot().performTouchInput { click(center) }
        compose.onNodeWithText("Remove sticker").performClick()
        compose.runOnIdle { assertTrue(artwork.marks.isEmpty()) }
    }

    @Test
    fun draggingAndPinchingAStickerClampItsOwnScaleAndPosition() {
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
        val sticker = BitmapSticker(emote, Anchor(Offset(0.5f, 0.25f)))
        val overlay = ReviewOverlay(Captions(), listOf(sticker))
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
    fun stillMarksBetweenAnimatedStickersHoldOnlyTheirOwnPixels() {
        val bytes = java.util.Base64.getDecoder().decode(
            "R0lGODlhAQABAIAAAAAAAP///yH5BAAUAAAALAAAAAABAAEAAAICRAEAIfkEACgAAAAsAAAAAAEAAQAAAgJMAQA7",
        )
        val emote = requireNotNull(Emote.decode(bytes, animated = true))
        val highlighter = InkBrush(InkTool.Highlighter, Color.Red)
        // Six animated stickers, each followed by a short stroke that overlaps it.
        val marks = (0 until 6).flatMap { index ->
            val y = 0.1f + index * 0.15f
            listOf(
                BitmapSticker(emote, Anchor(Offset(0.5f, y), scale = 0.5f)),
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
    fun photoAndVideoOverlaysUseTheSameStickerAndTextPlacement() {
        val sticker = Bitmap.createBitmap(48, 24, Bitmap.Config.ARGB_8888)
        sticker.eraseColor(android.graphics.Color.RED)
        val style = LetterStyle(anchor = Anchor(Offset(0.5f, 0.25f)))
        val overlay = ReviewOverlay(
            Captions(items = listOf(Caption(1, "Hello", 0.1f, style))),
            listOf(BitmapSticker(Emote(sticker), Anchor(Offset(0.25f, 0.75f), scale = 2f))),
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
