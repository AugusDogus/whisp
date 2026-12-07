package whisp.chat.media

import android.app.Application
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class VideoPosterTest {
    private val frame = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)

    @Test
    fun `a frame that times out is tried again`() = runTest {
        // Seen on the emulator: the send sheet's video thumbnail stayed empty when the
        // first extraction timed out while the review's player held the decoder.
        var calls = 0
        val poster = VideoPoster.retrying { calls += 1; if (calls < 3) null else frame }

        assertSame(frame, poster)
        assertEquals(3, calls)
    }

    @Test
    fun `an unreadable video gives up after a few tries`() = runTest {
        var calls = 0
        val poster = VideoPoster.retrying { calls += 1; throw IllegalArgumentException("not a video") }

        assertNull(poster)
        assertEquals(VideoPoster.ATTEMPTS, calls)
    }
}
