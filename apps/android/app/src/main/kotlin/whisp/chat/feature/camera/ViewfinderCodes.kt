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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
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
import whisp.chat.core.parseAddFriendLink
import kotlin.coroutines.resume

/** How often the viewfinder is read. */
private const val INTERVAL_MS = 200L

/** How long a code stays offered after it was last seen, so a shaky hand doesn't flicker it. */
private const val HOLD_MS = 1_500L

/**
 * The username of a whisp code in the viewfinder while [enabled], or null.
 *
 * It copies the viewfinder's SurfaceView at half size five times a second and
 * reads the copy with ML Kit, adding no camera stream. On a Pixel 8 Pro that
 * measured +33 mW, against +413 mW for a CameraX ImageAnalysis stream, which
 * also makes CameraX share one stream between preview and video and turns off
 * zero-shutter-lag photos (docs/native/camera-code-scanning.md).
 */
@Composable
fun rememberViewfinderCode(enabled: Boolean): String? {
    val view = LocalView.current
    var found by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(enabled, view) {
        found = null
        if (!enabled) return@LaunchedEffect
        val scanner = BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build(),
        )
        val copies = HandlerThread("viewfinder-codes").apply { start() }
        try {
            var lastSeen = 0L
            var bitmap: Bitmap? = null
            while (currentCoroutineContext().isActive) {
                val started = SystemClock.elapsedRealtime()
                val surface = viewfinderSurface(view.rootView)
                if (surface != null) {
                    val width = surface.width / 2
                    val height = surface.height / 2
                    val frame = bitmap?.takeIf { it.width == width && it.height == height }
                        ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap = it }
                    val username = if (copy(surface, frame, Handler(copies.looper))) read(scanner, frame) else null
                    if (username != null) {
                        found = username
                        lastSeen = started
                    } else if (started - lastSeen > HOLD_MS) {
                        found = null
                    }
                }
                delay((INTERVAL_MS - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(0))
            }
        } finally {
            scanner.close()
            copies.quitSafely()
        }
    }
    return found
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
            view is SurfaceView -> if (view.isShown && view.width > 1 && view.holder.surface.isValid) surfaces += view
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

private suspend fun read(scanner: com.google.mlkit.vision.barcode.BarcodeScanner, frame: Bitmap): String? =
    suspendCancellableCoroutine { continuation ->
        scanner.process(InputImage.fromBitmap(frame, 0))
            .addOnCompleteListener(Dispatchers.Default.asExecutor()) { task ->
                val codes = if (task.isSuccessful) task.result else emptyList()
                continuation.resume(codes.firstNotNullOfOrNull { it.rawValue?.let(::parseAddFriendLink) })
            }
    }
