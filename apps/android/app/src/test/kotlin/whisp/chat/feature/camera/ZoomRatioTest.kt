package whisp.chat.feature.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class ZoomRatioTest {
    @Test
    fun `pinching stays within the lens range`() {
        assertEquals(1f, zoomRatio(0.4f, min = 1f, max = 8f), 0f)
        assertEquals(8f, zoomRatio(20f, min = 1f, max = 8f), 0f)
        assertEquals(2.5f, zoomRatio(2.5f, min = 0.5f, max = 8f), 0f)
    }

    @Test
    fun `zoom stops at the offered maximum even when the lens goes further`() {
        assertEquals(MAX_ZOOM, zoomRatio(80f, min = 1f, max = 100f), 0f)
    }
}
