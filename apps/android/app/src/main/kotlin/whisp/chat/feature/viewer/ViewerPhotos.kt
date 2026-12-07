package whisp.chat.feature.viewer

import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Scale
import coil3.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A view-once photo, decoded off the main thread for the viewer. */
sealed interface ViewerPhoto {
    data object Decoding : ViewerPhoto

    data class Ready(val bitmap: ImageBitmap) : ViewerPhoto

    /** Coil could not decode it; the viewer falls back to loading it in place. */
    data object Unreadable : ViewerPhoto
}

/**
 * Decodes the viewer's photos ahead of time: the one on screen and the one decrypted
 * next ([ViewerViewModel.upNext]), so a tap shows the next photo on the same frame
 * the old one starts to burn. A photo stays while [retain] asks for it or while it
 * is on screen ([hold]): the outgoing photo burns after its plaintext was released,
 * so it could not be decoded again. Nothing is cached anywhere else ([coil]).
 */
@Stable
class ViewerPhotos(
    private val scope: CoroutineScope,
    private val decode: suspend (path: String) -> ViewerPhoto,
) {
    private val photos = mutableStateMapOf<String, ViewerPhoto>()
    private val jobs = mutableMapOf<String, Job>()
    private var retained = emptySet<String>()
    private val held = mutableMapOf<String, Int>()

    /** Starts decoding [path] unless it already is (or was). */
    fun prepare(path: String) {
        if (path in jobs) return
        photos[path] = ViewerPhoto.Decoding
        jobs[path] = scope.launch { photos[path] = decode(path) }
    }

    /** The photo at [path]; starts decoding it if nobody asked yet. */
    operator fun get(path: String): ViewerPhoto {
        prepare(path)
        return photos[path] ?: ViewerPhoto.Decoding
    }

    /** Keeps only [paths] (the current and next photos) and whatever is still on screen. */
    fun retain(paths: Set<String>) {
        retained = paths
        prune()
    }

    /** [path] is on screen: kept until [release], whatever [retain] says meanwhile. */
    fun hold(path: String) {
        held[path] = (held[path] ?: 0) + 1
    }

    /** [path] left the screen (once per [hold]). */
    fun release(path: String) {
        val count = held[path] ?: return
        if (count > 1) held[path] = count - 1 else held.remove(path)
        prune()
    }

    private fun prune() {
        for (path in jobs.keys - retained - held.keys) {
            jobs.remove(path)?.cancel()
            photos.remove(path)
        }
    }

    companion object {
        /**
         * Decodes with Coil, once, at the window's size, with Coil's memory and disk
         * caches off, so no decrypted photo outlives the viewer.
         */
        fun coil(context: Context, scope: CoroutineScope, width: Int, height: Int) = ViewerPhotos(scope) { path ->
            val request = ImageRequest.Builder(context)
                .data(java.io.File(path))
                .size(width, height)
                .scale(Scale.FILL)
                .memoryCachePolicy(CachePolicy.DISABLED)
                .diskCachePolicy(CachePolicy.DISABLED)
                .build()
            when (val result = SingletonImageLoader.get(context).execute(request)) {
                is SuccessResult -> ViewerPhoto.Ready(result.image.toBitmap().asImageBitmap())
                is ErrorResult -> ViewerPhoto.Unreadable
            }
        }
    }
}

/** The viewer's photo decoder; null outside the viewer (tests pass their own image). */
val LocalViewerPhotos = compositionLocalOf<ViewerPhotos?> { null }
