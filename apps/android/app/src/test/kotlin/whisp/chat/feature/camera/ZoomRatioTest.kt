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

    @Test
    fun `dragging up while recording zooms from where it started to the lens maximum`() {
        val zoom = ZoomState(ratio = 1f, min = 0.5f, max = 8f)
        assertEquals(1f, zoom.dragged(from = 1f, fraction = 0f), 0f)
        assertEquals(4.5f, zoom.dragged(from = 1f, fraction = 0.5f), 0.001f)
        assertEquals(8f, zoom.dragged(from = 1f, fraction = 2f), 0f)
        // Dragging down never zooms out past where the take started.
        assertEquals(2f, zoom.dragged(from = 2f, fraction = -1f), 0f)
    }
}
