package whisp.chat.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Rect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import whisp.chat.core.MediaKind
import whisp.chat.feature.camera.CaptionBurner
import whisp.chat.feature.camera.Captions
import whisp.chat.feature.camera.CapturedMedia
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.ceil

/**
 * Crops photos to the reviewed frame and draws any captions before saving or
 * queuing a send. Videos use a Media3 bitmap overlay.
 */
class MediaCaptionBurner(private val context: Context) : CaptionBurner {
    override suspend fun burn(media: CapturedMedia, captions: Captions, output: File) {
        val bands = captions.burned.map { CaptionBand.Band(it.text.trim(), it.position) }
        try {
            when (media.kind) {
                MediaKind.PHOTO -> withContext(Dispatchers.Default) { photo(media.file, bands, captions.viewportAspect, output) }
                MediaKind.VIDEO -> video(media.file, bands, captions.viewportAspect, output)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw IOException("Not enough memory to prepare the capture.", e)
        } catch (e: RuntimeException) {
            throw IOException("The capture could not be prepared.", e)
        }
    }

    private fun photo(source: File, bands: List<CaptionBand.Band>, viewportAspect: Float?, output: File) {
        if (viewportAspect == null || !viewportAspect.isFinite() || viewportAspect <= 0f) {
            throw IOException("The photo review size is unavailable.")
        }
        // ImageDecoder applies EXIF orientation before cropping. Keep full resolution
        // for gallery saves without allocating a second full-size bitmap.
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            val visible = CaptionBand.visible(width, height, viewportAspect)
            // Round inward so no pixels outside the review enter the export.
            val left = ceil(visible.left).toInt()
            val top = ceil(visible.top).toInt()
            val crop = Rect(left, top, width - left, height - top)
            if (crop.isEmpty) throw IOException("The photo review frame is empty.")
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = bands.isNotEmpty()
            decoder.crop = crop
        }
        try {
            if (bands.isNotEmpty()) CaptionBand.drawAll(Canvas(bitmap), bitmap.width, bitmap.height, bands, null)
            FileOutputStream(output).use { stream ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)) throw IOException("JPEG encoding failed.")
            }
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun video(source: File, bands: List<CaptionBand.Band>, viewportAspect: Float?, output: File) {
        val size = withContext(Dispatchers.IO) { VideoTranscoder.outputSize(source) }
        val overlay = CaptionBand.overlay(size.width, size.height, bands, viewportAspect)
        try {
            VideoTranscoder.transcode(context, source, output, overlay)
        } finally {
            overlay.recycle()
        }
    }
}
