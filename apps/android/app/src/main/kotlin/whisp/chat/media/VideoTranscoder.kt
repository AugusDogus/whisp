package whisp.chat.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.annotation.OptIn
import androidx.core.graphics.createBitmap
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.Effect
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.Crop
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.min
import kotlin.math.roundToInt

/** A video's upright (display) size. */
data class VideoSize(val width: Int, val height: Int) {
    val shortSide: Int get() = min(width, height)

    /** Round inward to encoder-compatible dimensions before scaling or adding captions. */
    fun croppedTo(aspect: Float): VideoSize {
        val visible = CaptionBand.visible(width, height, aspect)
        val crop = VideoSize(visible.width.toInt().even(), visible.height.toInt().even())
        if (crop.shortSide <= 0) throw IOException("The video review frame is empty.")
        return crop
    }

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
 * an optional full-frame overlay (markup and captions). Transformer needs a Looper,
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

    /** The send worker compresses an already framed export, so it needs no further crop. */
    suspend fun transcode(
        context: Context,
        input: File,
        output: File,
        viewportAspect: Float? = null,
        edits: ReviewOverlay? = null,
    ) {
        val source = withContext(Dispatchers.IO) { size(input) }
        val crop = viewportAspect?.let { source.croppedTo(it) } ?: source
        render(context, input, output, source, crop, edits)
    }

    suspend fun animate(context: Context, image: File, size: VideoSize, output: File, edits: ReviewOverlay) {
        val loop = edits.durationMs
        require(loop > 0)
        val duration = (loop * ((3000 + loop - 1) / loop)).coerceAtMost(8000)
        render(context, image, output, size, size.fitShortSide(size.shortSide), edits, duration)
    }

    private suspend fun render(
        context: Context, input: File, output: File, source: VideoSize, crop: VideoSize, edits: ReviewOverlay?,
        imageDurationMs: Long? = null,
    ) {
        val size = crop.fitShortSide(MAX_SHORT_SIDE)
        var overlay: Bitmap? = null
        try {
            // Every raster (the frame and an animation's static layers) is drawn off the
            // main thread, where a video export is started from; freed below either way.
            val layer = withContext(Dispatchers.Default) {
                if (edits == null || edits.isEmpty) return@withContext null
                // The animator erases and repaints every frame, so its buffer starts blank.
                val frame = if (edits.durationMs > 0) createBitmap(size.width, size.height) else edits.videoFrame(size)
                    ?: return@withContext null
                overlay = frame
                if (edits.durationMs > 0) {
                    val paint = edits.animator(frame)
                    object : BitmapOverlay() {
                        override fun getBitmap(presentationTimeUs: Long): Bitmap {
                            paint(presentationTimeUs / 1000)
                            return frame
                        }
                    }
                } else {
                    BitmapOverlay.createStaticBitmapOverlay(frame)
                }
            }
            // Returns only once Transformer stopped, even when cancelled, so no render
            // thread can draw into the bitmaps freed below.
            export(context, input, output, source, crop, layer, imageDurationMs)
        } finally {
            overlay?.recycle()
            edits?.recycleLayers()
        }
    }

    private suspend fun export(
        context: Context, input: File, output: File, source: VideoSize, crop: VideoSize, overlay: BitmapOverlay?, imageDurationMs: Long?,
    ) {
        val effects = buildList<Effect> {
            if (crop != source) {
                // Media3 applies rotation first. Crop uses normalized coordinates from -1 to 1.
                val x = crop.width.toFloat() / source.width
                val y = crop.height.toFloat() / source.height
                add(Crop(-x, x, -y, y))
            }
            if (crop.shortSide > MAX_SHORT_SIDE) add(Presentation.createForShortSide(MAX_SHORT_SIDE))
            if (overlay != null) add(OverlayEffect(listOf(overlay)))
        }
        val media = MediaItem.Builder().setUri(android.net.Uri.fromFile(input))
        if (imageDurationMs != null) media.setMimeType(MimeTypes.IMAGE_JPEG).setImageDurationMs(imageDurationMs)
        val item = EditedMediaItem.Builder(media.build())
            .apply { if (imageDurationMs != null) setFrameRate(30) }
            .setEffects(Effects(emptyList(), effects))
            .build()
        output.delete()
        runExport(
            Dispatchers.Main,
            start = { finish ->
                Transformer.Builder(context.applicationContext)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    // No location, capture time, or other metadata leaves the device.
                    .setMuxerFactory(InAppMp4Muxer.Factory { entries -> entries.clear() })
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) = finish(null)

                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) =
                            finish(IOException("Video processing failed (${exportException.errorCodeName}).", exportException))
                    })
                    .build()
                    .also { it.start(item, output.absolutePath) }
            },
            // A no-op once the export ended.
            cancel = Transformer::cancel,
        )
        if (output.length() == 0L) throw IOException("Video processing produced an empty file.")
    }

    /**
     * Starts an export on [thread] (Transformer's application thread) and waits for
     * [start]'s `finish`. A cancelled wait resumes on [thread] and calls [cancel] there
     * before rethrowing; Transformer.cancel blocks until its pipeline is released. So
     * whether the caller is cancelled during setup or mid-export, this returns only after
     * rendering stopped, and the caller can free what the render threads read.
     */
    internal suspend fun <T> runExport(
        thread: CoroutineDispatcher,
        start: (finish: (Throwable?) -> Unit) -> T,
        cancel: (T) -> Unit,
    ) = withContext(thread) {
        val done = CompletableDeferred<Unit>()
        val export = start { error -> if (error == null) done.complete(Unit) else done.completeExceptionally(error) }
        try {
            done.await()
        } catch (e: CancellationException) {
            try {
                cancel(export)
            } catch (failure: RuntimeException) {
                e.addSuppressed(failure)
            }
            throw e
        }
    }
}
