package whisp.chat.media

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class VideoFramingTest {
    @Test
    fun `crop uses upright dimensions and rounds fractional edges inward before resizing`() {
        assertEquals(VideoSize(180, 360), VideoSize(640, 360).croppedTo(0.5f))
        assertEquals(VideoSize(360, 180), VideoSize(360, 640).croppedTo(2f))
        assertEquals(VideoSize(360, 640), VideoSize(360, 640).croppedTo(9f / 16f))
        val tall = VideoSize(1080, 1920).croppedTo(0.451f)
        assertEquals(VideoSize(864, 1920), tall)
        assertEquals(VideoSize(720, 1600), tall.fitShortSide(720))
    }

    @Test(expected = IOException::class)
    fun `an empty crop cannot fall back to the source`() {
        VideoSize(1080, 1920).croppedTo(0.0001f)
    }
}
