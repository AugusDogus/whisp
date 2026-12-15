package whisp.chat.media

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.MediaKind
import whisp.chat.feature.camera.Caption
import whisp.chat.feature.camera.Captions
import whisp.chat.feature.camera.CapturedMedia
import whisp.chat.feature.camera.ExportTarget
import whisp.chat.feature.camera.Ink
import whisp.chat.feature.camera.InkBrush
import whisp.chat.feature.camera.InkTool
import whisp.chat.feature.camera.InkWidth
import whisp.chat.feature.send.SendArtifacts
import whisp.chat.feature.send.SerialMediaCompressor
import java.io.IOException

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class PhotoFramingTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val renderer = MediaCaptionBurner(context)

    @Test
    fun `saved and compressed photos exclude hidden edges with or without captions`() = runBlocking {
        val source = folder.newFile("source.png")
        val image = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.BLACK)
        image.setPixels(IntArray(200 * 400) { Color.WHITE }, 0, 200, 100, 0, 200, 400)
        source.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val media = CapturedMedia(source, MediaKind.PHOTO)
        for (bands in listOf(emptyList(), listOf(Caption(1, "hello", 0.5f)))) {
            val saved = folder.newFile()
            val sent = folder.newFile()
            renderer.burn(media, Captions(items = bands, viewportAspect = 0.5f), emptyList(), saved, ExportTarget.Library)
            SerialMediaCompressor(context).compress(media.kind, saved.path, sent.path)
            for (file in listOf(saved, sent)) {
                val output = BitmapFactory.decodeFile(file.path)
                assertEquals(200, output.width)
                assertEquals(400, output.height)
                assertTrue(Color.red(output.getPixel(0, 20)) > 230)
                assertTrue(Color.red(output.getPixel(199, 20)) > 230)
                assertEquals(bands.isNotEmpty(), Color.red(output.getPixel(4, 200)) < 160)
            }
        }
    }

    @Test
    fun `crop is in upright coordinates and rounds fractional edges inward`() = runBlocking {
        val source = folder.newFile("rotated.jpg")
        val image = Bitmap.createBitmap(402, 300, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.WHITE)
        source.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ExifInterface(source).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        val output = folder.newFile()
        renderer.burn(CapturedMedia(source, MediaKind.PHOTO), Captions(viewportAspect = 1.7f), emptyList(), output, ExportTarget.Library)
        val result = BitmapFactory.decodeFile(output.path)
        assertEquals(300, result.width)
        assertEquals(176, result.height)
    }

    @Test
    fun markupUsesTheReviewedFrameInPhotosAndVideoOverlays() = runBlocking {
        val source = folder.newFile("markup.png")
        val image = Bitmap.createBitmap(1000, 800, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.BLACK)
        source.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val marks = listOf(
            Ink(InkBrush(width = InkWidth.Thick), listOf(Offset(0.1f, 0.75f), Offset(0.4f, 0.75f))),
        )
        val edits = Captions(viewportAspect = 0.5f)
        val saved = folder.newFile()
        val sent = folder.newFile()
        renderer.burn(CapturedMedia(source, MediaKind.PHOTO), edits, marks, saved, ExportTarget.Library)
        SerialMediaCompressor(context).compress(MediaKind.PHOTO, saved.path, sent.path)
        val video = requireNotNull(ReviewOverlay(edits, marks).videoFrame(VideoSize(200, 400)))
        for (frame in listOf(BitmapFactory.decodeFile(saved.path), BitmapFactory.decodeFile(sent.path), video)) {
            assertTrue(Color.red(frame.getPixel(frame.width / 4, frame.height * 3 / 4)) > 230)
            assertTrue(Color.red(frame.getPixel(frame.width / 2, frame.height * 3 / 4)) < 20)
        }
    }

    @Test
    fun `send exports decode once at the send size and the compressor keeps their bytes`() = runBlocking {
        val source = folder.newFile("large.jpg")
        val image = Bitmap.createBitmap(4000, 3000, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.WHITE)
        source.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ExifInterface(source).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "10/1,0/1,0/1")
            saveAttributes()
        }
        val media = CapturedMedia(source, MediaKind.PHOTO)
        val edits = Captions(items = listOf(Caption(1, "hello", 0.1f)), viewportAspect = 0.5f)
        val library = folder.newFile()
        val sent = folder.newFile()
        renderer.burn(media, edits, emptyList(), library, ExportTarget.Library)
        renderer.burn(media, edits, emptyList(), sent, ExportTarget.Send)

        // Upright 3000 x 4000, cropped to the 0.5 review aspect.
        val full = BitmapFactory.decodeFile(library.path)
        assertEquals(2000, full.width)
        assertEquals(4000, full.height)
        val small = BitmapFactory.decodeFile(sent.path)
        assertTrue(maxOf(small.width, small.height) <= SerialMediaCompressor.MAX_EDGE)
        assertTrue(maxOf(small.width, small.height) >= SerialMediaCompressor.MAX_EDGE - 2)
        assertEquals(0.5f, small.width.toFloat() / small.height, 0.01f)
        // The caption band sits at the same place as in the library copy.
        for (frame in listOf(full, small)) {
            assertTrue(Color.red(frame.getPixel(frame.width / 2, frame.height / 10)) < 160)
            assertTrue(Color.red(frame.getPixel(frame.width / 2, frame.height / 2)) > 230)
        }
        val exif = ExifInterface(sent)
        assertEquals(null, exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        assertEquals(ExifInterface.ORIENTATION_UNDEFINED, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))

        val compressed = folder.newFile()
        SerialMediaCompressor(context).compress(MediaKind.PHOTO, sent.path, compressed.path)
        assertTrue(sent.readBytes().contentEquals(compressed.readBytes()))
        // Files not exported for a send are compressed as before, and kinds must match.
        val recompressed = folder.newFile()
        SerialMediaCompressor(context).compress(MediaKind.PHOTO, library.path, recompressed.path)
        assertEquals(SerialMediaCompressor.MAX_EDGE, BitmapFactory.decodeFile(recompressed.path).height)
        assertEquals(false, SendArtifacts.contains(sent, MediaKind.VIDEO))
    }

    @Test
    fun eraserHitsStrokesButLeavesHollowCentersAlone() {
        val size = Size(400f, 800f)
        for (tool in InkTool.entries) {
            val mark = Ink(InkBrush(tool), listOf(Offset(0.25f, 0.25f), Offset(0.75f, 0.75f))).prepare(size)
            val hollow = tool == InkTool.Rectangle || tool == InkTool.Ellipse
            assertEquals(!hollow, mark.touches(Offset(200f, 400f)))
            assertEquals(hollow, mark.touches(Offset(200f, 200f)))
        }
    }

    @Test(expected = IOException::class)
    fun `missing review size never exports the original`() = runBlocking {
        val source = folder.newFile()
        val image = Bitmap.createBitmap(40, 80, Bitmap.Config.ARGB_8888)
        source.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        renderer.burn(CapturedMedia(source, MediaKind.PHOTO), Captions(), emptyList(), folder.newFile(), ExportTarget.Library)
    }
}
