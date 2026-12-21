package whisp.chat.feature.camera

import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pixel video snapshots can report TORCH and converged exposure while the LED
 * is still READY. Meter Auto before lighting, then wait for an exposed, lit
 * preview frame. Keep the same torch as video through the JPEG capture.
 */
internal class PhotoTorch {
    private enum class Exposure { Waiting, Bright, Dark, Adjusting, Lit }

    private val exposure = MutableStateFlow(Exposure.Waiting)
    private var litFrames = 0

    fun callback() = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            val flash = result[CaptureResult.FLASH_STATE]
            val auto = result[CaptureResult.CONTROL_AE_MODE] == CaptureResult.CONTROL_AE_MODE_ON_AUTO_FLASH
            val ae = if (auto || flash == CaptureResult.FLASH_STATE_FIRED) result[CaptureResult.CONTROL_AE_STATE] else null
            frame(ae, flash)
        }
    }

    fun frame(ae: Int?, flash: Int?) {
        val settled = ae == CaptureResult.CONTROL_AE_STATE_CONVERGED || ae == CaptureResult.CONTROL_AE_STATE_LOCKED
        // On the Pixel 8 Pro AE can still report the unlit exposure for the first
        // two FIRED frames before it starts metering the newly lit scene.
        litFrames = if (flash == CaptureResult.FLASH_STATE_FIRED) litFrames + 1 else 0
        exposure.value = when {
            litFrames > 2 && settled -> Exposure.Lit
            litFrames > 0 -> Exposure.Adjusting
            ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED -> Exposure.Dark
            settled -> Exposure.Bright
            else -> Exposure.Waiting
        }
    }

    suspend fun capture(mode: FlashMode, torch: (Boolean) -> Unit, save: suspend () -> Boolean): Boolean {
        if (mode == FlashMode.Off) return save()
        if (mode == FlashMode.Auto) {
            val metered = withTimeoutOrNull(500) {
                exposure.first { it == Exposure.Dark || it == Exposure.Bright }
            }
            if (metered != Exposure.Dark) return save()
        }
        exposure.value = Exposure.Waiting
        try {
            torch(true)
            // In a moving scene metering can keep searching. Only fall back
            // if the latest frame still confirms that the torch fired.
            val result = withTimeoutOrNull(1500) { exposure.first { it == Exposure.Lit } } ?: exposure.value
            if (result != Exposure.Lit && result != Exposure.Adjusting) return false
            return save()
        } finally {
            torch(false)
        }
    }
}
