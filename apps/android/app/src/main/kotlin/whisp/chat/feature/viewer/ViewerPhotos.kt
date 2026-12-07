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
 * the old one starts to burn. Decoded once at screen size; Coil's memory and disk
 * caches are off, so nothing outlives [retain] dropping it or the viewer closing.
 */
@Stable
class ViewerPhotos(
    private val context: Context,
    private val scope: CoroutineScope,
    private val width: Int,
    private val height: Int,
) {
    private val photos = mutableStateMapOf<String, ViewerPhoto>()
    private val jobs = mutableMapOf<String, Job>()

    /** Starts decoding [path] unless it already is (or was). */
    fun prepare(path: String) {
        if (path in jobs) return
        photos[path] = ViewerPhoto.Decoding
        jobs[path] = scope.launch {
            val request = ImageRequest.Builder(context)
                .data(java.io.File(path))
                .size(width, height)
                .scale(Scale.FILL)
                .memoryCachePolicy(CachePolicy.DISABLED)
                .diskCachePolicy(CachePolicy.DISABLED)
                .build()
            photos[path] = when (val result = SingletonImageLoader.get(context).execute(request)) {
                is SuccessResult -> ViewerPhoto.Ready(result.image.toBitmap().asImageBitmap())
                is ErrorResult -> ViewerPhoto.Unreadable
            }
        }
    }

    /** The photo at [path]; starts decoding it if nobody asked yet. */
    operator fun get(path: String): ViewerPhoto {
        prepare(path)
        return photos[path] ?: ViewerPhoto.Decoding
    }

    /** Drops every photo but [paths] (the burning, current and next ones). */
    fun retain(paths: Set<String>) {
        for (path in jobs.keys - paths) {
            jobs.remove(path)?.cancel()
            photos.remove(path)
        }
    }
}

/** The viewer's photo decoder; null outside the viewer (tests pass their own image). */
val LocalViewerPhotos = compositionLocalOf<ViewerPhotos?> { null }
