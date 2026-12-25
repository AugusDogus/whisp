package whisp.chat.feature.camera

import whisp.chat.observability.Observability
import whisp.chat.observability.TelemetryRecord
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CaptureRequest
import android.os.Build
import androidx.annotation.VisibleForTesting
import androidx.camera.camera2.interop.camera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.core.SessionConfig
import androidx.camera.core.MeteringPoint
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume

enum class Lens { Back, Front }

/** Highest zoom ratio offered, whatever the lens supports beyond it (as on iOS). */
const val MAX_ZOOM = 10f

/** [requested] clamped to the lens range [min]..[max], and to [MAX_ZOOM]. */
fun zoomRatio(requested: Float, min: Float, max: Float): Float = requested.coerceIn(min, maxOf(min, minOf(max, MAX_ZOOM)))

enum class FlashMode(val cameraX: Int) {
    Off(ImageCapture.FLASH_MODE_OFF),
    Auto(ImageCapture.FLASH_MODE_AUTO),
    On(ImageCapture.FLASH_MODE_ON),
    ;

    fun next(): FlashMode = entries[(ordinal + 1) % entries.size]
}

internal fun photoCapture(lens: Lens, withVideo: Boolean): ImageCapture =
    ImageCapture.Builder()
        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
        .apply {
            // With video bound, CameraX meters with the torch. On Pixels the snapshot
            // can revert to ALWAYS_FLASH and lose the light for just the saved frame.
            // Keep torch-compatible AE on the still without forcing the LED on.
            if (lens == Lens.Back && withVideo && Build.MANUFACTURER == "Google" && Build.MODEL.startsWith("Pixel ")) {
                camera2Interop {
                    stillCaptureRequest[CaptureRequest.CONTROL_AE_MODE] = CaptureRequest.CONTROL_AE_MODE_ON
                }
            }
        }
        .build()

sealed interface CameraAvailability {
    data object Starting : CameraAvailability

    data object Ready : CameraAvailability

    /** The camera is there but couldn't start (another app holds it, a HAL error). */
    data object Failed : CameraAvailability

    /** This device has no camera at all. */
    data object None : CameraAvailability

    /**
     * What a closed camera reports: it starts again on the next bind, and nothing
     * may use it before then. Only [None], a fact of the device, outlives it.
     */
    fun released(): CameraAvailability = if (this == None) None else Starting
}

/** The bound lens's zoom: the current ratio and what it offers (capped at [MAX_ZOOM]). */
data class ZoomState(val ratio: Float, val min: Float, val max: Float) {
    /** The quick stops: 0.5 only with an ultra wide, then 1x and 2x. */
    val stops: List<Float>
        get() = buildList {
            if (min < 0.95f) add(if (min <= 0.5f) 0.5f else min)
            add(1f)
            if (max >= 2f) add(2f)
        }

    /** The stop the ratio sits on, if any. */
    val selectedStop: Float?
        get() = stops.firstOrNull { kotlin.math.abs(it - ratio) < 0.05f }

    /**
     * Drag up while recording: [fraction] of the way (0 at the press, 1 a full drag
     * up) from [from], the ratio when the take began, to the lens's maximum.
     */
    fun dragged(from: Float, fraction: Float): Float = from + (max - from) * fraction.coerceIn(0f, 1f)
}

/** How a hold-to-record take ended. */
sealed interface RecordingResult {
    /** A playable file (also when the duration limit or leaving the app stopped it). */
    data object Saved : RecordingResult

    data object Failed : RecordingResult

    companion object {
        /** From a [VideoRecordEvent.Finalize]'s [error] and how many bytes were recorded. */
        fun of(error: Int, recordedBytes: Long): RecordingResult = when (error) {
            VideoRecordEvent.Finalize.ERROR_NONE,
            VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED,
            -> Saved
            // The camera stopped with the activity (Home, screen off, recreation).
            // CameraX still finishes the file with what was recorded until then.
            VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE -> if (recordedBytes > 0) Saved else Failed
            else -> Failed
        }
    }
}

/**
 * CameraX preview, still capture, and video capture bound to a lifecycle. Not a view
 * model: the binding must follow a lifecycle, and capture state worth keeping (the
 * media) lives in the view model.
 */
class CameraController(private val context: Context) {
    private val _zoom = MutableStateFlow<ZoomState?>(null)
    val zoom: StateFlow<ZoomState?> = _zoom.asStateFlow()

    private val _hasFlash = MutableStateFlow(true)

    /** Whether the bound lens can flash (a flash unit, or the screen for the front camera). */
    val hasFlash: StateFlow<Boolean> = _hasFlash.asStateFlow()

    private val _availability = MutableStateFlow<CameraAvailability>(CameraAvailability.Starting)
    val availability: StateFlow<CameraAvailability> = _availability.asStateFlow()

    @VisibleForTesting
    internal val preview = Preview.Builder().build()
    private val viewfinders = mutableListOf<Preview.SurfaceProvider>()
    private var imageCapture: ImageCapture? = null
    private var photoTorch: PhotoTorch? = null
    private var screenFlash: ImageCapture.ScreenFlash? = null

    // 720p is what gets sent: recording more only costs battery and compression time.
    private val recorder = Recorder.Builder()
        .setQualitySelector(QualitySelector.fromOrderedList(listOf(Quality.HD, Quality.SD, Quality.FHD)))
        .build()
    private val videoCapture = VideoCapture.Builder(recorder)
        .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
        .build()
    private var boundLens = Lens.Back
    private var camera: Camera? = null
    private var provider: ProcessCameraProvider? = null
    private var boundOwner: LifecycleOwner? = null

    /** Screens bound right now (two overlap during a navigation transition). */
    private var binders = 0
    private var flash = FlashMode.Off
    private var recording: Recording? = null

    /**
     * A SurfaceRequest is single-use. Register each new viewfinder directly with
     * CameraX so leaving review gets a fresh request without reopening the lens.
     * During navigation the newest view owns the preview until it leaves.
     */
    internal fun attachViewfinder(surface: Preview.SurfaceProvider) {
        viewfinders.add(surface)
        preview.setSurfaceProvider(surface)
    }

    internal fun detachViewfinder(surface: Preview.SurfaceProvider) {
        val active = viewfinders.lastOrNull() === surface
        viewfinders.remove(surface)
        if (active) preview.setSurfaceProvider(viewfinders.lastOrNull())
    }

    /** Binds until cancelled. Relaunch to switch [lens]. */
    suspend fun bind(owner: LifecycleOwner, lens: Lens) {
        binders++
        try {
            if (camera != null && boundOwner === owner && boundLens == lens) {
                // Another screen is still bound during a navigation transition.
                _availability.value = CameraAvailability.Ready
            } else {
                open(owner, lens)
            }
            awaitCancellation()
        } finally {
            binders--
            recording?.stop()
            recording = null
            if (binders == 0) release()
        }
    }

    /** Closes the camera now. */
    fun release() {
        boundOwner?.let { camera?.cameraInfo?.zoomState?.removeObservers(it) }
        provider?.unbindAll()
        camera = null
        imageCapture = null
        photoTorch = null
        boundOwner = null
        _zoom.value = null
        _availability.update { it.released() }
    }

    private suspend fun open(owner: LifecycleOwner, lens: Lens) {
        // CameraX reports HAL and initialization trouble with assorted exceptions
        // (InitializationException, IllegalArgumentException for a missing lens,
        // IllegalStateException, ...). Any of them means no camera, not a crash.
        val provider = try {
            ProcessCameraProvider.awaitInstance(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Observability.actionFailed(e, "initialize camera")
            _availability.value = CameraAvailability.Failed
            return
        }
        if (provider.availableCameraInfos.isEmpty()) {
            _availability.value = CameraAvailability.None
            return
        }
        _availability.value = CameraAvailability.Starting
        val selector = when (lens) {
            Lens.Back -> CameraSelector.DEFAULT_BACK_CAMERA
            Lens.Front -> CameraSelector.DEFAULT_FRONT_CAMERA
        }
        this.provider = provider
        try {
            release()
            var photo = photoCapture(lens, withVideo = true)
            camera = try {
                if (lens == Lens.Back && Build.MANUFACTURER == "Google" && Build.MODEL == "Pixel 8 Pro") {
                    val torch = PhotoTorch()
                    val session = SessionConfig.Builder(listOf(preview, photo, videoCapture))
                        .camera2Interop { repeatingCaptureCallback = torch.callback() }
                        .build()
                    provider.bindToLifecycle(owner, selector, session).also { photoTorch = torch }
                } else {
                    provider.bindToLifecycle(owner, selector, preview, photo, videoCapture)
                }
            } catch (e: IllegalArgumentException) {
                // A camera that cannot stream all three at once still takes photos.
                provider.unbindAll()
                photo = photoCapture(lens, withVideo = false)
                provider.bindToLifecycle(owner, selector, preview, photo)
            }
            imageCapture = photo
            boundLens = lens
            boundOwner = owner
            // The front camera flashes with the screen; a back lens needs a flash unit.
            _hasFlash.value = lens == Lens.Front || camera?.cameraInfo?.hasFlashUnit() == true
            applyFlash()
            camera?.cameraInfo?.zoomState?.observe(owner) { state ->
                _zoom.value = ZoomState(state.zoomRatio, state.minZoomRatio, minOf(state.maxZoomRatio, MAX_ZOOM))
            }
            _availability.value = CameraAvailability.Ready
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Observability.actionFailed(e, "bind camera")
            _availability.value = CameraAvailability.Failed
        }
    }

    /**
     * Focuses and meters at ([x], [y]) in the preview surface's coordinates
     * (Expo `useCameraFocus`), then returns to continuous autofocus.
     */
    fun focus(point: MeteringPoint) {
        val camera = camera ?: return
        camera.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
    }

    /** Multiplies the zoom ratio by [scale], within what the lens offers and [MAX_ZOOM]. */
    fun zoomBy(scale: Float) {
        val camera = camera ?: return
        val state = camera.cameraInfo.zoomState.value ?: return
        val ratio = zoomRatio(state.zoomRatio * scale, state.minZoomRatio, state.maxZoomRatio)
        camera.cameraControl.setZoomRatio(ratio)
    }

    /** Jumps to a zoom stop (0.5, 1x, 2x), within what the lens offers. */
    fun setZoom(ratio: Float) {
        val camera = camera ?: return
        val state = camera.cameraInfo.zoomState.value ?: return
        camera.cameraControl.setZoomRatio(zoomRatio(ratio, state.minZoomRatio, state.maxZoomRatio))
    }

    fun setFlash(mode: FlashMode) {
        flash = mode
        applyFlash()
    }

    /**
     * How the front camera flashes: [screenFlash] lights the subject with a white,
     * full-brightness screen (Expo's front flash overlay). Null turns it off.
     */
    fun setScreenFlash(screenFlash: ImageCapture.ScreenFlash?) {
        this.screenFlash = screenFlash
        applyFlash()
    }

    private fun applyFlash() {
        val photo = imageCapture ?: return
        val screen = screenFlash.takeIf { boundLens == Lens.Front && flash == FlashMode.On }
        if (screen == null) {
            photo.flashMode = if (photoTorch != null && flash == FlashMode.On) ImageCapture.FLASH_MODE_OFF else flash.cameraX
        }
        photo.screenFlash = screen
        if (screen != null) photo.flashMode = ImageCapture.FLASH_MODE_SCREEN
    }

    /** Writes a JPEG to [file]. Returns false when CameraX could not capture. */
    suspend fun capture(file: File): Boolean {
        val photo = imageCapture ?: return false
        val torch = photoTorch ?: return savePhoto(photo, file)
        val control = camera?.cameraControl ?: return false
        return torch.capture(
            flash,
            torch = { enabled ->
                // Do not start another CameraX flash sequence on top of the video light.
                if (imageCapture === photo) {
                    if (enabled) photo.flashMode = ImageCapture.FLASH_MODE_OFF
                    control.enableTorch(enabled)
                    if (!enabled) applyFlash()
                }
            },
            save = { imageCapture === photo && savePhoto(photo, file) },
        )
    }

    private suspend fun savePhoto(photo: ImageCapture, file: File): Boolean = suspendCancellableCoroutine { continuation ->
        val metadata = ImageCapture.Metadata().apply {
            // Match the mirrored selfie preview; compression honors the EXIF flip.
            isReversedHorizontal = boundLens == Lens.Front
        }
        val options = ImageCapture.OutputFileOptions.Builder(file).setMetadata(metadata).build()
        photo.takePicture(
            options,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    if (continuation.isActive) continuation.resume(true)
                }

                override fun onError(exception: ImageCaptureException) {
                    if (continuation.isActive) {
                        Observability.actionFailed(exception, "capture photo")
                        continuation.resume(false)
                    }
                }
            },
        )
    }

    /**
     * Records into [file] until [stopRecording] or [maxDurationMs], with sound when
     * the microphone permission is granted. Returns once the file is finalized.
     */
    @SuppressLint("MissingPermission") // Audio is only enabled after the permission check below.
    suspend fun record(file: File, maxDurationMs: Long): RecordingResult = suspendCancellableCoroutine { continuation ->
        val options = FileOutputOptions.Builder(file).setDurationLimitMillis(maxDurationMs).build()
        val pending = videoCapture.output.prepareRecording(context, options).let { pending ->
            val audio = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (audio) pending.withAudioEnabled() else pending
        }
        val torch = flash == FlashMode.On && boundLens == Lens.Back
        if (torch) camera?.cameraControl?.enableTorch(true)
        val started = try {
            pending.start(ContextCompat.getMainExecutor(context)) { event ->
                if (event !is VideoRecordEvent.Finalize) return@start
                if (torch) camera?.cameraControl?.enableTorch(false)
                recording = null
                val result = RecordingResult.of(event.error, event.recordingStats.numBytesRecorded)
                if (continuation.isActive) {
                    if (result == RecordingResult.Failed) Observability.record(TelemetryRecord.mediaFailure("record video", event.error))
                    continuation.resume(result)
                }
            }
        } catch (e: IllegalStateException) {
            Observability.actionFailed(e, "start recording")
            // Video capture is not bound (camera cannot stream it) or already recording.
            if (torch) camera?.cameraControl?.enableTorch(false)
            continuation.resume(RecordingResult.Failed)
            return@suspendCancellableCoroutine
        }
        recording = started
        continuation.invokeOnCancellation { started.stop() }
    }

    fun stopRecording() {
        recording?.stop()
    }
}
