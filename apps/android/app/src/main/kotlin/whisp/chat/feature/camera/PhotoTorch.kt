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
 * With VideoCapture bound, CameraX 1.7 runs torch-as-flash using session options
 * snapshotted before the torch is turned on, and some HALs report converged
 * exposure while the LED is still READY. Meter Auto before lighting, enable the
 * torch before takePicture so the snapshot inherits it, and wait for a lit,
 * settled preview frame.
 */
internal class PhotoTorch {
    private enum class Exposure(val lit: Boolean = false) {
        Waiting, Unlit, Bright, Dark, JustLit(true), Adjusting(true), Settled(true)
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
                    else -> Exposure.Unlit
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
            // startup alone can consume the early frames.
            withTimeoutOrNull(1500) {
                exposure.first { it.lit }
                withTimeoutOrNull(250) { exposure.first { it == Exposure.Adjusting || it == Exposure.Settled } }
                // Bright scenes may stay converged throughout.
                if (exposure.value != Exposure.JustLit) exposure.first { it == Exposure.Settled }
            }
            // No frames arrived at all (stalled camera). Live cameras whose HAL
            // never reports FLASH_STATE_FIRED during torch mode still save once
            // the metering window elapses.
            if (exposure.value == Exposure.Waiting) return false
            return save()
        } finally {
            torch(false)
        }
    }
}
