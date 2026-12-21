package whisp.chat.feature.camera

import android.hardware.camera2.CaptureResult
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoTorchTest {
    @Test
    fun `a torch request with READY is not light and FIRED must finish metering`() = runTest {
        val events = mutableListOf<String>()
        val torch = PhotoTorch()
        val result = async {
            torch.capture(FlashMode.On, { events.add("torch $it") }) {
                events.add("photo")
                true
            }
        }
        yield()
        torch.frame(CaptureResult.CONTROL_AE_STATE_CONVERGED, CaptureResult.FLASH_STATE_READY)
        // Pixel 8 Pro reports the old exposure on the first two lit frames.
        repeat(2) {
            torch.frame(CaptureResult.CONTROL_AE_STATE_CONVERGED, CaptureResult.FLASH_STATE_FIRED)
            yield()
            assertEquals(listOf("torch true"), events)
        }
        torch.frame(CaptureResult.CONTROL_AE_STATE_SEARCHING, CaptureResult.FLASH_STATE_FIRED)
        yield()
        assertEquals(listOf("torch true"), events)
        torch.frame(CaptureResult.CONTROL_AE_STATE_CONVERGED, CaptureResult.FLASH_STATE_FIRED)
        assertTrue(result.await())
        assertEquals(listOf("torch true", "photo", "torch false"), events)
    }

    @Test
    fun `auto meters before deciding and skips the torch in daylight`() = runTest {
        for (dark in listOf(false, true)) {
            val torch = PhotoTorch()
            val events = mutableListOf<String>()
            val result = async {
                torch.capture(FlashMode.Auto, { events.add("torch $it") }) {
                    events.add("photo")
                    true
                }
            }
            yield()
            assertTrue(events.isEmpty())
            torch.frame(
                if (dark) CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED else CaptureResult.CONTROL_AE_STATE_CONVERGED,
                CaptureResult.FLASH_STATE_READY,
            )
            yield()
            repeat(3) { torch.frame(CaptureResult.CONTROL_AE_STATE_CONVERGED, CaptureResult.FLASH_STATE_FIRED) }
            assertTrue(result.await())
            assertEquals(if (dark) listOf("torch true", "photo", "torch false") else listOf("photo"), events)
        }
    }

    @Test
    fun `off always saves immediately even if the scene needs light`() = runTest {
        val torch = PhotoTorch()
        torch.frame(CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED, CaptureResult.FLASH_STATE_READY)
        assertTrue(torch.capture(FlashMode.Off, { error("unexpected torch") }) { true })
    }

    @Test
    fun `a moving subject can still be captured if the light stays on`() = runTest {
        val torch = PhotoTorch()
        val events = mutableListOf<String>()
        val result = async {
            torch.capture(FlashMode.On, { events.add("torch $it") }) {
                events.add("photo")
                false
            }
        }
        yield()
        torch.frame(CaptureResult.CONTROL_AE_STATE_SEARCHING, CaptureResult.FLASH_STATE_FIRED)
        yield()
        assertEquals(listOf("torch true"), events)
        assertFalse(result.await())
        assertEquals(listOf("torch true", "photo", "torch false"), events)
    }

    @Test
    fun `a dark timeout or cancellation switches the torch off without saving`() = runTest {
        for (cancel in listOf(false, true)) {
            val events = mutableListOf<Boolean>()
            val result = async {
                PhotoTorch().capture(FlashMode.On, { events.add(it) }) { error("unlit photo") }
            }
            yield()
            if (cancel) result.cancelAndJoin() else assertFalse(result.await())
            assertEquals(listOf(true, false), events)
        }
    }
}
