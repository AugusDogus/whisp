package whisp.chat.feature.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.SurfaceRequest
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume

enum class Lens { Back, Front }

/** How long the camera stays open after the screen that bound it goes away. */
const val LINGER_MS = 5_000L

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

sealed interface CameraAvailability {
    data object Starting : CameraAvailability

    data object Ready : CameraAvailability

    /** The camera is there but couldn't start (another app holds it, a HAL error). */
    data object Failed : CameraAvailability

    /** This device has no camera at all. */
    data object None : CameraAvailability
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
    /** A playable file (also when the duration limit stopped it). */
    data object Saved : RecordingResult

    data object Failed : RecordingResult
}

/**
 * CameraX preview, still capture, and video capture bound to a lifecycle. Not a view
 * model: the binding must follow a lifecycle, and capture state worth keeping (the
 * media) lives in the view model.
 *
 * Given a [lingerScope], the camera outlives the screen that bound it for
 * [LINGER_MS]: leaving only detaches the preview, and binding the same lens to the
 * same owner again within that time reattaches it instead of reopening the camera
 * (CameraX's bind blocks the main thread for tens of milliseconds). The home pager
 * drops the camera's page as soon as it is swiped off screen, so without this a
 * look at Friends and back restarted the camera every time.
 */
class CameraController(private val context: Context, private val lingerScope: CoroutineScope? = null) {
    private val _surfaceRequest = MutableStateFlow<SurfaceRequest?>(null)
    val surfaceRequest: StateFlow<SurfaceRequest?> = _surfaceRequest.asStateFlow()

    private val _zoom = MutableStateFlow<ZoomState?>(null)
    val zoom: StateFlow<ZoomState?> = _zoom.asStateFlow()

    private val _hasFlash = MutableStateFlow(true)

    /** Whether the bound lens can flash (a flash unit, or the screen for the front camera). */
    val hasFlash: StateFlow<Boolean> = _hasFlash.asStateFlow()

    private val _availability = MutableStateFlow<CameraAvailability>(CameraAvailability.Starting)
    val availability: StateFlow<CameraAvailability> = _availability.asStateFlow()

    private val preview = Preview.Builder().build()
    private val surfaceProvider = Preview.SurfaceProvider { request -> _surfaceRequest.value = request }
    private val imageCapture = ImageCapture.Builder()
        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
        .build()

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
    private var pendingRelease: Job? = null
    private var flash = FlashMode.Off
    private var recording: Recording? = null

    /** Binds until cancelled. Relaunch to switch [lens]. */
    suspend fun bind(owner: LifecycleOwner, lens: Lens) {
        pendingRelease?.cancel()
        pendingRelease = null
        binders++
        try {
            if (camera != null && boundOwner === owner && boundLens == lens) {
                // Still open from a moment ago: only the preview needs a surface again.
                preview.setSurfaceProvider(surfaceProvider)
                _availability.value = CameraAvailability.Ready
            } else {
                open(owner, lens)
            }
            awaitCancellation()
        } finally {
            binders--
            recording?.stop()
            recording = null
            if (binders == 0) {
                // The viewfinder is gone: stop streaming to it now, close the camera later.
                preview.setSurfaceProvider(null)
                _surfaceRequest.value = null
                val scope = lingerScope
                if (scope == null) {
                    release()
                } else {
                    pendingRelease = scope.launch {
                        delay(LINGER_MS)
                        release()
                    }
                }
            }
        }
    }

    /** Closes the camera now. */
    fun release() {
        pendingRelease?.cancel()
        pendingRelease = null
        boundOwner?.let { camera?.cameraInfo?.zoomState?.removeObservers(it) }
        provider?.unbindAll()
        camera = null
        boundOwner = null
        _zoom.value = null
        _surfaceRequest.value = null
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
            preview.setSurfaceProvider(surfaceProvider)
            camera = try {
                provider.bindToLifecycle(owner, selector, preview, imageCapture, videoCapture)
            } catch (e: IllegalArgumentException) {
                // A camera that cannot stream all three at once still takes photos.
                provider.unbindAll()
                provider.bindToLifecycle(owner, selector, preview, imageCapture)
            }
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
            _availability.value = CameraAvailability.Failed
        }
    }

    /**
     * Focuses and meters at ([x], [y]) in the preview surface's coordinates
     * (Expo `useCameraFocus`), then returns to continuous autofocus.
     */
    fun focus(x: Float, y: Float) {
        val camera = camera ?: return
        val resolution = _surfaceRequest.value?.resolution ?: return
        val point = SurfaceOrientedMeteringPointFactory(resolution.width.toFloat(), resolution.height.toFloat())
            .createPoint(x, y)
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
        if (screenFlash == null) imageCapture.flashMode = flash.cameraX
        imageCapture.screenFlash = screenFlash
        applyFlash()
    }

    private fun applyFlash() {
        val screen = boundLens == Lens.Front && flash == FlashMode.On && imageCapture.screenFlash != null
        imageCapture.flashMode = if (screen) ImageCapture.FLASH_MODE_SCREEN else flash.cameraX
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
                val saved = event.error == VideoRecordEvent.Finalize.ERROR_NONE ||
                    event.error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED
                if (continuation.isActive) continuation.resume(if (saved) RecordingResult.Saved else RecordingResult.Failed)
            }
        } catch (e: IllegalStateException) {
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
