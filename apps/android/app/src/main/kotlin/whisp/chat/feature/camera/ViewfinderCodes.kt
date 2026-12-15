package whisp.chat.feature.camera

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import whisp.chat.core.parseAddFriendLink
import whisp.chat.ui.app.LocalPageInView
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/** How often the viewfinder is read. */
private const val INTERVAL_MS = 200L

/** How long a code stays offered after it was last seen, so a shaky hand doesn't flicker it. */
private const val HOLD_MS = 1_500L

/**
 * Reports the username of a whisp code in the viewfinder to [onCode] (null when
 * there is none) while [enabled], the page is in view and the app is in front.
 *
 * It copies the viewfinder's SurfaceView at half size five times a second and
 * reads the copy with ML Kit, adding no camera stream. On a Pixel 8 Pro that
 * measured +33 mW, against +413 mW for a CameraX ImageAnalysis stream, which
 * also makes CameraX share one stream between preview and video and turns off
 * zero-shutter-lag photos (docs/native/camera-code-scanning.md).
 *
 * A leaf of its own, so visibility and lifecycle changes recompose only it. The
 * first read waits one interval (a swipe passing the camera sets nothing up),
 * and the scanner, its thread and the frame are made off the main thread.
 */
@Composable
fun ViewfinderCodes(enabled: Boolean, onCode: (String?) -> Unit) {
    val view = LocalView.current
    val resumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
    val active = enabled && LocalPageInView.current && resumed
    val report by rememberUpdatedState(onCode)
    LaunchedEffect(active, view) {
        report(null)
        if (!active) return@LaunchedEffect
        delay(INTERVAL_MS)
        // Closed however this ends, including when cancelled while it is being made.
        val made = AtomicReference<CodeReader?>(null)
        try {
            withContext(Dispatchers.Default) { made.set(CodeReader()) }
            val reader = made.get() ?: return@LaunchedEffect
            var lastSeen = 0L
            var bitmap: Bitmap? = null
            while (currentCoroutineContext().isActive) {
                val started = SystemClock.elapsedRealtime()
                val surface = viewfinderSurface(view.rootView)
                if (surface != null) {
                    val width = surface.width / 2
                    val height = surface.height / 2
                    val frame = bitmap?.takeIf { it.width == width && it.height == height }
                        ?: withContext(Dispatchers.Default) { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }
                            .also { bitmap = it }
                    val username = if (copy(surface, frame, reader.handler)) read(reader.scanner, frame) else null
                    if (username != null) {
                        report(username)
                        lastSeen = started
                    } else if (started - lastSeen > HOLD_MS) {
                        report(null)
                    }
                }
                delay((INTERVAL_MS - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(0))
            }
        } finally {
            made.get()?.close()
        }
    }
}

/** ML Kit's QR scanner and the thread viewfinder copies land on. */
private class CodeReader {
    val scanner: BarcodeScanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build(),
    )
    private val copies = HandlerThread("viewfinder-codes").apply { start() }
    val handler = Handler(copies.looper)

    fun close() {
        scanner.close()
        copies.quitSafely()
    }
}

/**
 * The camera's SurfaceView (CameraX's PreviewView draws into it; CameraXViewfinder
 * draws into a child SurfaceControl PixelCopy can't read): the only visible one
 * with a live surface. None (or
 * more than one, as when a video plays over the camera) means nothing is read.
 */
private fun viewfinderSurface(root: View): SurfaceView? {
    val surfaces = mutableListOf<SurfaceView>()
    fun collect(view: View) {
        when {
            // At least 2 px either way, so the half-size frame is never 0 px.
            view is SurfaceView -> if (view.isShown && view.width > 1 && view.height > 1 && view.holder.surface.isValid) {
                surfaces += view
            }
            view is ViewGroup -> for (index in 0 until view.childCount) collect(view.getChildAt(index))
        }
    }
    collect(root)
    return surfaces.singleOrNull()
}

private suspend fun copy(surface: SurfaceView, into: Bitmap, handler: Handler): Boolean =
    suspendCancellableCoroutine { continuation ->
        try {
            PixelCopy.request(surface, into, { result -> continuation.resume(result == PixelCopy.SUCCESS) }, handler)
        } catch (_: IllegalArgumentException) {
            // The surface went away between finding it and copying it.
            continuation.resume(false)
        }
    }

private suspend fun read(scanner: BarcodeScanner, frame: Bitmap): String? =
    suspendCancellableCoroutine { continuation ->
        scanner.process(InputImage.fromBitmap(frame, 0))
            .addOnCompleteListener(Dispatchers.Default.asExecutor()) { task ->
                val codes = if (task.isSuccessful) task.result else emptyList()
                continuation.resume(codes.firstNotNullOfOrNull { it.rawValue?.let(::parseAddFriendLink) })
            }
    }
