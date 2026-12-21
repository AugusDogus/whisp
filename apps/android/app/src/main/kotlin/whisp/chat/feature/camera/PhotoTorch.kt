package whisp.chat.feature.camera

import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pixel video snapshots can report TORCH and converged exposure while the LED
 * is still READY. Meter Auto before lighting, then wait for an exposed, lit
 * preview frame. Keep the same torch as video through the JPEG capture.
 */
internal class PhotoTorch {
    private enum class Exposure(val lit: Boolean = false) {
        Waiting, Bright, Dark, JustLit(true), Adjusting(true), Settled(true)
    }

    private val exposure = MutableStateFlow(Exposure.Waiting)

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
        exposure.update { previous ->
            // The first FIRED results can still carry the old exposure. Only
            // trust convergence after the camera meters the newly lit scene.
            if (flash == CaptureResult.FLASH_STATE_FIRED) {
                when {
                    !settled -> Exposure.Adjusting
                    previous == Exposure.Adjusting || previous == Exposure.Settled -> Exposure.Settled
                    else -> Exposure.JustLit
                }
            } else {
                when {
                    ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED -> Exposure.Dark
                    settled -> Exposure.Bright
                    else -> Exposure.Waiting
                }
            }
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
            // Give metering a chance to start from the first lit result. Torch
            // startup alone can consume the entire window on the Pixel 8 Pro.
            withTimeoutOrNull(1500) {
                exposure.first { it.lit }
                withTimeoutOrNull(250) { exposure.first { it == Exposure.Adjusting || it == Exposure.Settled } }
                // Bright scenes may stay converged throughout.
                if (exposure.value != Exposure.JustLit) exposure.first { it == Exposure.Settled }
            }
            // A moving subject may keep metering busy. Still require actual light.
            if (!exposure.value.lit) return false
            return save()
        } finally {
            torch(false)
        }
    }
}
