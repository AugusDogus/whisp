package whisp.chat.media

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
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
            renderer.burn(media, Captions(items = bands, viewportAspect = 0.5f), saved)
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
        renderer.burn(CapturedMedia(source, MediaKind.PHOTO), Captions(viewportAspect = 1.7f), output)
        val result = BitmapFactory.decodeFile(output.path)
        assertEquals(300, result.width)
        assertEquals(176, result.height)
    }

    @Test(expected = IOException::class)
    fun `missing review size never exports the original`() = runBlocking {
        val source = folder.newFile()
        val image = Bitmap.createBitmap(40, 80, Bitmap.Config.ARGB_8888)
        source.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        renderer.burn(CapturedMedia(source, MediaKind.PHOTO), Captions(), folder.newFile())
    }
}
