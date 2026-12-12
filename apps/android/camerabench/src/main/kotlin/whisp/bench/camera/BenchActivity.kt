package whisp.bench.camera

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.MediaMetadataRetriever
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Compares ways to find codes in the live camera on a real phone. Each scenario
 * binds the app's own use cases (preview, 720p video, minimize-latency photos)
 * plus one way of getting frames to a decoder, then logs one JSON line per run
 * under the `CamBench` tag. "Perf run" measures with whatever is in view;
 * "Detection run" is for pointing the phone at a whisp code.
 */
class BenchActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var status: TextView
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val uiExecutor by lazy { ContextCompat.getMainExecutor(this) }
    private val copyThread = HandlerThread("pixelcopy").apply { start() }
    private val scanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build(),
    )

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        previewView = PreviewView(this).apply { implementationMode = PreviewView.ImplementationMode.PERFORMANCE }
        status = TextView(this).apply { setTextColor(0xFFFFFFFF.toInt()); setBackgroundColor(0x88000000.toInt()); textSize = 12f }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 240, 0, 0)
            addView(Button(context).apply { text = "Perf run"; setOnClickListener { start(detection = false) } })
            addView(Button(context).apply { text = "Detection run"; setOnClickListener { start(detection = true) } })
            addView(status)
        }
        setContentView(
            FrameLayout(this).apply {
                addView(previewView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                addView(buttons, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            },
        )
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.CAMERA)
        }
    }

    private var running = false

    private fun start(detection: Boolean) {
        if (running) return
        running = true
        lifecycleScope.launch {
            val provider = ProcessCameraProvider.awaitInstance(this@BenchActivity)
            val order = if (detection) DETECTION else PERF + PERF.reversed()
            if (detection) for (left in 5 downTo 1) {
                say("aim at the code: starting in $left")
                delay(1000)
            }
            for ((index, scenario) in order.withIndex()) {
                say("${index + 1}/${order.size} ${scenario.name}")
                val result = run(provider, scenario, detection)
                Log.i(TAG, result)
            }
            provider.unbindAll()
            say("done")
            Log.i(TAG, "{\"done\":true}")
            running = false
        }
    }

    private fun say(text: String) {
        status.text = text
        Log.i(TAG, "# $text")
    }

    /** What one scenario measured. */
    private class Counters {
        val sessionFrames = AtomicInteger()
        val frameDurationNs = AtomicLong()
        val analyzed = AtomicInteger()
        val found = AtomicInteger()
        val latenciesMs = java.util.Collections.synchronizedList(mutableListOf<Long>())
        var firstFoundMs = -1L
        var measuring = false
        var startedAt = 0L

        fun reset() {
            sessionFrames.set(0); frameDurationNs.set(0); analyzed.set(0); found.set(0); latenciesMs.clear()
            firstFoundMs = -1L
            startedAt = SystemClock.elapsedRealtime()
            measuring = true
        }

        fun decoded(latencyMs: Long, hit: Boolean) {
            if (!measuring) return
            analyzed.incrementAndGet()
            latenciesMs += latencyMs
            if (hit) {
                found.incrementAndGet()
                if (firstFoundMs < 0) firstFoundMs = SystemClock.elapsedRealtime() - startedAt
            }
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private suspend fun run(provider: ProcessCameraProvider, scenario: Scenario, detection: Boolean): String {
        provider.unbindAll()
        val counters = Counters()
        val previewBuilder = Preview.Builder()
        Camera2Interop.Extender(previewBuilder).setSessionCaptureCallback(
            object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    if (!counters.measuring) return
                    counters.sessionFrames.incrementAndGet()
                    result.get(CaptureResult.SENSOR_FRAME_DURATION)?.let { counters.frameDurationNs.addAndGet(it) }
                }
            },
        )
        val preview = previewBuilder.build().also { it.surfaceProvider = previewView.surfaceProvider }
        val imageCapture = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
        val recorder = Recorder.Builder()
            .setQualitySelector(QualitySelector.fromOrderedList(listOf(Quality.HD, Quality.SD, Quality.FHD)))
            .build()
        val videoCapture = VideoCapture.withOutput(recorder)
        val analysis = scenario.analysis?.let { size ->
            ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(ResolutionStrategy(size, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                        .build(),
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { it.setAnalyzer(analysisExecutor, analyzer(scenario, counters)) }
        }
        val useCases = buildList<UseCase> {
            add(preview)
            add(imageCapture)
            if (scenario.video == VideoBinding.Always) add(videoCapture)
            analysis?.let(::add)
        }
        val bindStart = SystemClock.elapsedRealtime()
        val bindError = try {
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, *useCases.toTypedArray())
            null
        } catch (e: IllegalArgumentException) {
            e.message ?: e.javaClass.simpleName
        }
        val bindMs = SystemClock.elapsedRealtime() - bindStart
        if (bindError != null) return json(scenario, "bindError" to quote(bindError))

        delay(WARMUP_MS)
        val copier = if (scenario.pixelCopy) lifecycleScope.launch { pixelCopyLoop(counters) } else null
        val cpuStart = processCpuMs()
        val wallStart = SystemClock.elapsedRealtime()
        val windowStartNs = SystemClock.elapsedRealtimeNanos()
        counters.reset()
        val currents = mutableListOf<Long>()
        val battery = getSystemService(BatteryManager::class.java)
        val window = if (detection) DETECTION_MS else MEASURE_MS
        while (SystemClock.elapsedRealtime() - wallStart < window) {
            currents += battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            delay(250)
        }
        counters.measuring = false
        val windowEndNs = SystemClock.elapsedRealtimeNanos()
        val wall = SystemClock.elapsedRealtime() - wallStart
        val cpu = processCpuMs() - cpuStart
        copier?.cancel()

        val photoMs = if (detection) emptyList() else List(3) { takePhoto(imageCapture).also { delay(500) } }
        val video = if (detection) null else recordOnce(provider, scenario, videoCapture, analysis)
        val sorted = counters.latenciesMs.toList().sorted()
        val frames = counters.sessionFrames.get()
        return json(
            scenario,
            "bindMs" to bindMs.toString(),
            "windowStartNs" to windowStartNs.toString(),
            "windowEndNs" to windowEndNs.toString(),
            "previewRes" to quote(preview.resolutionInfo?.resolution.toString()),
            "analysisRes" to quote(analysis?.resolutionInfo?.resolution.toString()),
            "videoRes" to quote(videoCapture.resolutionInfo?.resolution.toString()),
            "sessionFps" to "%.1f".format(frames * 1000.0 / wall),
            "frameDurationMs" to "%.2f".format(if (frames == 0) 0.0 else counters.frameDurationNs.get() / frames / 1e6),
            "decodesPerSec" to "%.1f".format(counters.analyzed.get() * 1000.0 / wall),
            "decodeP50Ms" to (sorted.getOrNull(sorted.size / 2) ?: -1).toString(),
            "decodeP95Ms" to (sorted.getOrNull(sorted.size * 95 / 100) ?: -1).toString(),
            "found" to counters.found.get().toString(),
            "firstFoundMs" to counters.firstFoundMs.toString(),
            "cpuPctOfOneCore" to "%.1f".format(cpu * 100.0 / wall),
            "avgCurrentMa" to "%.0f".format(currents.map { kotlin.math.abs(it) }.average() / 1000.0),
            "thermal" to getSystemService(PowerManager::class.java).currentThermalStatus.toString(),
            "photoMs" to photoMs.toString(),
            "videoStartMs" to (video?.first ?: -1).toString(),
            "videoFile" to quote(video?.second ?: ""),
        )
    }

    @OptIn(ExperimentalGetImage::class)
    private fun analyzer(scenario: Scenario, counters: Counters): ImageAnalysis.Analyzer {
        var lastDecode = 0L
        val zxing = QRCodeReader()
        return ImageAnalysis.Analyzer { proxy ->
            val now = SystemClock.elapsedRealtime()
            if (now - lastDecode < scenario.minIntervalMs) {
                proxy.close()
                return@Analyzer
            }
            lastDecode = now
            when (scenario.decoder) {
                Decoder.None -> proxy.close()
                Decoder.MlKit -> {
                    val media = proxy.image
                    if (media == null) {
                        proxy.close()
                        return@Analyzer
                    }
                    val started = SystemClock.elapsedRealtime()
                    scanner.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
                        .addOnCompleteListener(analysisExecutor) { task ->
                            val hit = task.isSuccessful && task.result.any { it.rawValue?.startsWith(LINK) == true }
                            counters.decoded(SystemClock.elapsedRealtime() - started, hit)
                            proxy.close()
                        }
                }
                Decoder.Zxing -> {
                    val started = SystemClock.elapsedRealtime()
                    val hit = decodeZxing(zxing, proxy)
                    counters.decoded(SystemClock.elapsedRealtime() - started, hit)
                    proxy.close()
                }
            }
        }
    }

    private fun decodeZxing(reader: QRCodeReader, proxy: ImageProxy): Boolean {
        val plane = proxy.planes[0]
        val width = proxy.width
        val height = proxy.height
        val buffer = plane.buffer
        val luminance = ByteArray(width * height)
        for (row in 0 until height) {
            buffer.position(row * plane.rowStride)
            buffer.get(luminance, row * width, width)
        }
        val source = PlanarYUVLuminanceSource(luminance, width, height, 0, 0, width, height, false)
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(source)), mapOf(DecodeHintType.TRY_HARDER to true)).text.startsWith(LINK)
        } catch (_: NotFoundException) {
            false
        } catch (_: com.google.zxing.ReaderException) {
            false
        } finally {
            reader.reset()
        }
    }

    /** Copies the viewfinder's SurfaceView at half size every 200 ms and decodes it with ML Kit. */
    private suspend fun pixelCopyLoop(counters: Counters) {
        val surface = findSurface(previewView)
        if (surface == null) {
            Log.w(TAG, "no SurfaceView in the PreviewView")
            return
        }
        val handler = Handler(copyThread.looper)
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            val started = SystemClock.elapsedRealtime()
            val bitmap = Bitmap.createBitmap(surface.width / 2, surface.height / 2, Bitmap.Config.ARGB_8888)
            val copied = CompletableDeferred<Int>()
            PixelCopy.request(surface, bitmap, { copied.complete(it) }, handler)
            if (copied.await() == PixelCopy.SUCCESS) {
                val done = CompletableDeferred<Boolean>()
                scanner.process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener(analysisExecutor) { task ->
                    done.complete(task.isSuccessful && task.result.any { it.rawValue?.startsWith(LINK) == true })
                }
                counters.decoded(SystemClock.elapsedRealtime() - started, done.await())
            }
            bitmap.recycle()
            delay((200 - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(0))
        }
    }

    private fun findSurface(view: View): SurfaceView? = when (view) {
        is SurfaceView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { findSurface(view.getChildAt(it)) }
        else -> null
    }

    private suspend fun takePhoto(capture: ImageCapture): Long {
        val started = SystemClock.elapsedRealtime()
        val done = CompletableDeferred<Unit>()
        capture.takePicture(
            uiExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    image.close()
                    done.complete(Unit)
                }

                override fun onError(exception: ImageCaptureException) {
                    Log.w(TAG, "photo failed", exception)
                    done.complete(Unit)
                }
            },
        )
        done.await()
        return SystemClock.elapsedRealtime() - started
    }

    /**
     * One 1.5 s clip. Returns the time from asking to record to recording, which
     * for [VideoBinding.OnRecord] includes swapping analysis out for video.
     */
    private suspend fun recordOnce(
        provider: ProcessCameraProvider,
        scenario: Scenario,
        videoCapture: VideoCapture<Recorder>,
        analysis: ImageAnalysis?,
    ): Pair<Long, String> {
        val started = SystemClock.elapsedRealtime()
        if (scenario.video == VideoBinding.OnRecord) {
            analysis?.let { provider.unbind(it) }
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, videoCapture)
        }
        val file = File(cacheDir, "bench-${scenario.name}.mp4")
        val recording = CompletableDeferred<Long>()
        val finalized = CompletableDeferred<Unit>()
        val active = videoCapture.output.prepareRecording(this, FileOutputOptions.Builder(file).build())
            .start(uiExecutor) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> recording.complete(SystemClock.elapsedRealtime() - started)
                    is VideoRecordEvent.Finalize -> {
                        recording.complete(-1)
                        finalized.complete(Unit)
                    }
                }
            }
        val startMs = recording.await()
        delay(1500)
        active.stop()
        finalized.await()
        val size = MediaMetadataRetriever().run {
            setDataSource(file.path)
            val text = "${extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)}x${extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)}"
            release()
            text
        }
        file.delete()
        if (scenario.video == VideoBinding.OnRecord) {
            provider.unbind(videoCapture)
            analysis?.let { provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, it) }
        }
        return startMs to size
    }

    private fun processCpuMs(): Long {
        val stat = File("/proc/self/stat").readText()
        val fields = stat.substringAfterLast(") ").split(" ")
        // utime and stime are fields 14 and 15; after the name, they are at 11 and 12.
        return (fields[11].toLong() + fields[12].toLong()) * 10
    }

    private fun json(scenario: Scenario, vararg fields: Pair<String, String>) =
        (listOf("scenario" to quote(scenario.name)) + fields).joinToString(",", "{", "}") { (k, v) -> "\"$k\":$v" }

    private fun quote(text: String) = "\"" + text.replace("\"", "'") + "\""

    override fun onDestroy() {
        scanner.close()
        analysisExecutor.shutdown()
        copyThread.quitSafely()
        super.onDestroy()
    }

    enum class VideoBinding { Always, OnRecord }

    enum class Decoder { None, MlKit, Zxing }

    data class Scenario(
        val name: String,
        val video: VideoBinding = VideoBinding.Always,
        val analysis: Size? = null,
        val decoder: Decoder = Decoder.MlKit,
        val minIntervalMs: Long = 0,
        val pixelCopy: Boolean = false,
    )

    private companion object {
        const val TAG = "CamBench"
        const val LINK = "whisp://add/"
        const val WARMUP_MS = 3_000L
        const val MEASURE_MS = 15_000L
        const val DETECTION_MS = 10_000L
        val VGA = Size(640, 480)
        val HD = Size(1280, 720)

        val PERF = listOf(
            Scenario("baseline"),
            Scenario("analysis-noop-vga", analysis = VGA, decoder = Decoder.None),
            Scenario("analysis-mlkit-vga-5hz", analysis = VGA, minIntervalMs = 200),
            Scenario("analysis-zxing-vga-5hz", analysis = VGA, decoder = Decoder.Zxing, minIntervalMs = 200),
            Scenario("analysis-mlkit-vga", analysis = VGA),
            Scenario("pixelcopy-mlkit-5hz", pixelCopy = true),
        )

        val DETECTION = listOf(
            Scenario("analysis-mlkit-vga-5hz", analysis = VGA, minIntervalMs = 200),
            Scenario("pixelcopy-mlkit-5hz", pixelCopy = true),
            Scenario("analysis-zxing-vga-5hz", analysis = VGA, decoder = Decoder.Zxing, minIntervalMs = 200),
            Scenario("analysis-mlkit-hd-5hz", analysis = HD, minIntervalMs = 200),
        )
    }
}
