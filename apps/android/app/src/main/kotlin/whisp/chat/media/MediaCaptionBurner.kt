package whisp.chat.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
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

/**
 * Draws the captions into the media's pixels before the send is enqueued, as the
 * Expo caption editor does: Canvas for photos, a Media3 bitmap overlay for videos.
 * The send's Compress step then sizes and strips the result as usual.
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
            throw IOException("Not enough memory to add the caption.", e)
        } catch (e: RuntimeException) {
            throw IOException("The caption could not be added: ${e.message}", e)
        }
    }

    private fun photo(source: File, bands: List<CaptionBand.Band>, viewportAspect: Float?, output: File) {
        val bitmap = PhotoDecoder.decodeUpright(source, maxEdge = PHOTO_EDGE)
        try {
            val canvasBitmap = if (bitmap.isMutable) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, true)
            CaptionBand.drawAll(Canvas(canvasBitmap), canvasBitmap.width, canvasBitmap.height, bands, viewportAspect)
            FileOutputStream(output).use { stream ->
                if (!canvasBitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)) throw IOException("JPEG encoding failed.")
            }
            if (canvasBitmap !== bitmap) canvasBitmap.recycle()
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

    private companion object {
        /** Large enough that the later 1280 px compression loses nothing. */
        const val PHOTO_EDGE = 2560
    }
}
