package whisp.chat.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.Effect
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min
import kotlin.math.roundToInt

/** A video's upright (display) size. */
data class VideoSize(val width: Int, val height: Int) {
    val shortSide: Int get() = min(width, height)

    /** The size after scaling the short side down to [maxShortSide] (never up), with even sides. */
    fun fitShortSide(maxShortSide: Int): VideoSize {
        if (shortSide <= maxShortSide) return VideoSize(width.even(), height.even())
        val scale = maxShortSide.toFloat() / shortSide
        return VideoSize((width * scale).roundToInt().even(), (height * scale).roundToInt().even())
    }

    private fun Int.even() = this - this % 2
}

/**
 * Media3 Transformer, wrapped as a suspend call: H.264 + AAC MP4, short side at
 * most [MAX_SHORT_SIDE] (720p), no metadata (location, dates) carried over, and
 * an optional full-frame overlay (the caption band). Transformer needs a Looper,
 * so it runs on the main thread; the encoding itself happens on its own threads.
 */
@OptIn(UnstableApi::class)
object VideoTranscoder {
    const val MAX_SHORT_SIDE = 720

    fun size(file: File): VideoSize {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (width == null || height == null || width <= 0 || height <= 0) {
                throw IOException("The video has no readable dimensions.")
            }
            return if (rotation % 180 == 0) VideoSize(width, height) else VideoSize(height, width)
        } catch (e: RuntimeException) {
            throw IOException("The video could not be read: ${e.message}", e)
        } finally {
            retriever.release()
        }
    }

    /**
     * Transcodes [input] to [output]. [overlay] is drawn over every frame; it must be
     * the output frame size (`size(input).fitShortSide(MAX_SHORT_SIDE)`).
     */
    suspend fun transcode(context: Context, input: File, output: File, overlay: Bitmap? = null) {
        val source = size(input)
        val effects = buildList<Effect> {
            if (source.shortSide > MAX_SHORT_SIDE) add(Presentation.createForShortSide(MAX_SHORT_SIDE))
            if (overlay != null) add(OverlayEffect(listOf(BitmapOverlay.createStaticBitmapOverlay(overlay))))
        }
        val item = EditedMediaItem.Builder(MediaItem.fromUri(android.net.Uri.fromFile(input)))
            .setEffects(Effects(emptyList(), effects))
            .build()
        output.delete()
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { continuation ->
                val transformer = Transformer.Builder(context.applicationContext)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    // No location, capture time, or other metadata leaves the device.
                    .setMuxerFactory(InAppMp4Muxer.Factory { entries -> entries.clear() })
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (continuation.isActive) continuation.resume(Unit)
                        }

                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(
                                    IOException("Video processing failed (${exportException.errorCodeName}).", exportException),
                                )
                            }
                        }
                    })
                    .build()
                // Transformer must be touched on its own (main) thread only.
                continuation.invokeOnCancellation { main.post { transformer.cancel() } }
                transformer.start(item, output.absolutePath)
            }
        }
        if (output.length() == 0L) throw IOException("Video processing produced an empty file.")
    }

    /** The frame size [transcode] produces for [input]: the size a caption overlay must have. */
    fun outputSize(input: File): VideoSize = size(input).fitShortSide(MAX_SHORT_SIDE)

    private val main = Handler(Looper.getMainLooper())
}
