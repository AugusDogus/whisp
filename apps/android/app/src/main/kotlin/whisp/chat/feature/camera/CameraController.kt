package whisp.chat.feature.camera

import android.content.Context
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume

enum class Lens { Back, Front }

enum class FlashMode(val cameraX: Int) {
    Off(ImageCapture.FLASH_MODE_OFF),
    Auto(ImageCapture.FLASH_MODE_AUTO),
    On(ImageCapture.FLASH_MODE_ON),
    ;

    fun next(): FlashMode = entries[(ordinal + 1) % entries.size]
}

sealed interface CameraAvailability {
    data object Starting : CameraAvailability

    data object Ready : CameraAvailability

    data object Failed : CameraAvailability
}

/**
 * CameraX preview + still capture bound to a lifecycle. Owned by the camera
 * screen's composition, not a view model: the binding must follow the screen's
 * lifecycle, and capture state worth keeping (the photo) lives in the view model.
 */
class CameraController(private val context: Context) {
    private val _surfaceRequest = MutableStateFlow<SurfaceRequest?>(null)
    val surfaceRequest: StateFlow<SurfaceRequest?> = _surfaceRequest.asStateFlow()

    private val _availability = MutableStateFlow<CameraAvailability>(CameraAvailability.Starting)
    val availability: StateFlow<CameraAvailability> = _availability.asStateFlow()

    private val preview = Preview.Builder().build().apply {
        setSurfaceProvider { request -> _surfaceRequest.value = request }
    }
    private val imageCapture = ImageCapture.Builder()
        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
        .build()
    private var boundLens = Lens.Back

    /** Binds until cancelled. Relaunch to switch [lens]. */
    suspend fun bind(owner: LifecycleOwner, lens: Lens) {
        // CameraX reports HAL and initialization trouble with assorted exceptions
        // (InitializationException, IllegalArgumentException for a missing lens,
        // IllegalStateException, ...). Any of them means no camera, not a crash.
        val provider = try {
            ProcessCameraProvider.awaitInstance(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _availability.value = CameraAvailability.Failed
            return
        }
        val selector = when (lens) {
            Lens.Back -> CameraSelector.DEFAULT_BACK_CAMERA
            Lens.Front -> CameraSelector.DEFAULT_FRONT_CAMERA
        }
        try {
            provider.unbindAll()
            provider.bindToLifecycle(owner, selector, preview, imageCapture)
            boundLens = lens
            _availability.value = CameraAvailability.Ready
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _availability.value = CameraAvailability.Failed
            return
        }
        try {
            awaitCancellation()
        } finally {
            provider.unbindAll()
            _surfaceRequest.value = null
        }
    }

    fun setFlash(mode: FlashMode) {
        imageCapture.flashMode = mode.cameraX
    }

    /** Writes a JPEG to [file]. Returns false when CameraX could not capture. */
    suspend fun capture(file: File): Boolean = suspendCancellableCoroutine { continuation ->
        val metadata = ImageCapture.Metadata().apply {
            // Match the mirrored selfie preview; compression honors the EXIF flip.
            isReversedHorizontal = boundLens == Lens.Front
        }
        val options = ImageCapture.OutputFileOptions.Builder(file).setMetadata(metadata).build()
        imageCapture.takePicture(
            options,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    if (continuation.isActive) continuation.resume(true)
                }

                override fun onError(exception: ImageCaptureException) {
                    if (continuation.isActive) continuation.resume(false)
                }
            },
        )
    }
}
