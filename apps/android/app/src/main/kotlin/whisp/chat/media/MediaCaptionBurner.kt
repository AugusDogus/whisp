package whisp.chat.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.ui.geometry.Size
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import whisp.chat.core.MediaKind
import whisp.chat.feature.camera.CaptionBurner
import whisp.chat.feature.camera.Captions
import whisp.chat.feature.camera.CapturedMedia
import whisp.chat.feature.camera.ExportTarget
import whisp.chat.feature.camera.Mark
import whisp.chat.feature.send.SendArtifacts
import whisp.chat.feature.send.SerialMediaCompressor
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Crops captures to the reviewed frame and draws markup and captions before saving or
 * queuing a send. Videos use a Media3 bitmap overlay.
 *
 * A send export is written in the send format ([SerialMediaCompressor]'s photo size and
 * quality; videos already leave [VideoTranscoder] at the send format) and registered with
 * [SendArtifacts], so the queued job does not decode and encode it a second time.
 */
class MediaCaptionBurner(private val context: Context) : CaptionBurner {
    override suspend fun burn(
        media: CapturedMedia,
        captions: Captions,
        marks: List<Mark>,
        output: File,
        target: ExportTarget,
    ) {
        val aspect = captions.viewportAspect
        if (aspect == null || !aspect.isFinite() || aspect <= 0f) {
            throw IOException("The capture review size is unavailable.")
        }
        val overlay = ReviewOverlay(captions, marks)
        try {
            when (media.kind) {
                MediaKind.PHOTO -> withContext(Dispatchers.Default) {
                    if (overlay.durationMs == 0L) {
                        if (target == ExportTarget.Send) {
                            photo(media.file, overlay, aspect, output, PhotoFormat.SEND)
                        } else {
                            photo(media.file, overlay, aspect, output, PhotoFormat.LIBRARY)
                        }
                    } else {
                        // Feed Media3 only upright, already cropped pixels. Input JPEGs can
                        // have EXIF rotation or a different aspect ratio from the review.
                        // The movie is at most 720p either way, so decode no more than that.
                        val still = File.createTempFile("framed-", ".jpg", output.parentFile)
                        try {
                            val size = photo(media.file, null, aspect, still, PhotoFormat.MOVIE_STILL)
                            VideoTranscoder.animate(context, still, size, output, overlay)
                        } finally {
                            still.delete()
                        }
                    }
                }
                MediaKind.VIDEO -> VideoTranscoder.transcode(context, media.file, output, aspect, overlay)
            }
            // Photos that became movies and videos both leave Media3 in the send format.
            if (target == ExportTarget.Send) {
                val kind = if (media.kind == MediaKind.PHOTO && overlay.durationMs == 0L) MediaKind.PHOTO else MediaKind.VIDEO
                withContext(Dispatchers.IO) { SendArtifacts.register(output, kind) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw IOException("Not enough memory to prepare the capture.", e)
        } catch (e: RuntimeException) {
            throw IOException("The capture could not be prepared.", e)
        }
    }

    /** Output limits: library saves keep every pixel; sends and movie stills decode only what they keep. */
    private enum class PhotoFormat(val fits: (VideoSize) -> Float, val quality: Int) {
        LIBRARY({ 1f }, 95),
        SEND({ max(it.width, it.height).let { edge -> min(1f, SerialMediaCompressor.MAX_EDGE.toFloat() / edge) } }, SerialMediaCompressor.JPEG_QUALITY),
        MOVIE_STILL({ min(1f, VideoTranscoder.MAX_SHORT_SIDE.toFloat() / it.shortSide) }, 95),
    }

    private fun photo(source: File, overlay: ReviewOverlay?, viewportAspect: Float, output: File, format: PhotoFormat): VideoSize {
        // ImageDecoder applies EXIF orientation before cropping. Keep full resolution
        // for gallery saves without allocating a second full-size bitmap. Smaller
        // outputs are decoded at their final scale, so no full-size bitmap exists.
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
            val full = CaptionBand.visible(info.size.width, info.size.height, viewportAspect)
            val scale = format.fits(VideoSize(full.width.toInt(), full.height.toInt()))
            // Round the decoded size down so the crop never exceeds the limit.
            val width = if (scale < 1f) floor(info.size.width * scale).toInt().coerceAtLeast(1) else info.size.width
            val height = if (scale < 1f) floor(info.size.height * scale).toInt().coerceAtLeast(1) else info.size.height
            if (scale < 1f) decoder.setTargetSize(width, height)
            val visible = CaptionBand.visible(width, height, viewportAspect)
            // Round inward so no pixels outside the review enter the export.
            val left = ceil(visible.left).toInt()
            val top = ceil(visible.top).toInt()
            val crop = Rect(left, top, width - left, height - top)
            if (crop.isEmpty) throw IOException("The photo review frame is empty.")
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = overlay != null && !overlay.isEmpty
            decoder.crop = crop
        }
        try {
            if (overlay != null && !overlay.isEmpty) overlay.drawOn(bitmap)
            FileOutputStream(output).use { stream ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, format.quality, stream)) throw IOException("JPEG encoding failed.")
            }
            return VideoSize(bitmap.width, bitmap.height)
        } finally {
            bitmap.recycle()
        }
    }
}

/** Same layer order for a cropped photo and a video frame. */
class ReviewOverlay(captions: Captions, private val marks: List<Mark>) {
    private val bands = captions.burned
    val durationMs = marks.maxOfOrNull { it.durationMs } ?: 0L
    val isEmpty get() = bands.isEmpty() && marks.isEmpty()

    fun drawOn(bitmap: Bitmap) = drawOn(Canvas(bitmap), bitmap.width, bitmap.height)

    fun drawOn(canvas: Canvas, width: Int, height: Int) {
        val size = Size(width.toFloat(), height.toFloat())
        marks.forEach { it.prepare(size).draw(canvas) }
        drawBands(canvas, width, height, size)
    }

    /**
     * Prepare geometry once per export and repaint the same transparent buffer. Static
     * marks and caption bands between animated marks are rendered once into their own
     * layer, in stacking order, so each frame redraws only what moves. A layer covers
     * only the pixels its marks paint, so marks interleaved with animated stickers never
     * hold a full-frame bitmap each; only a layer with caption bands spans the frame.
     */
    fun animator(bitmap: Bitmap): (Long) -> Unit {
        val canvas = Canvas(bitmap)
        val size = Size(bitmap.width.toFloat(), bitmap.height.toFloat())
        val frame = Rect(0, 0, bitmap.width, bitmap.height)
        val layers = mutableListOf<(Long) -> Unit>()
        val pending = mutableListOf<Mark>()
        fun flush(withBands: Boolean) {
            if (pending.isEmpty() && (!withBands || bands.isEmpty())) return
            val prepared = pending.map { it.prepare(size) }
            pending.clear()
            val area = if (withBands && bands.isNotEmpty() || prepared.any { it.bounds == null }) {
                Rect(frame)
            } else {
                val union = RectF()
                prepared.forEach { union.union(requireNotNull(it.bounds)) }
                Rect().also { union.roundOut(it) }.takeIf { it.intersect(frame) } ?: return
            }
            val layer = createBitmap(area.width(), area.height())
            // Whole-pixel offset: the layer is pixel-identical to drawing in place.
            val layerCanvas = Canvas(layer).apply { translate(-area.left.toFloat(), -area.top.toFloat()) }
            prepared.forEach { it.draw(layerCanvas) }
            if (withBands) drawBands(layerCanvas, bitmap.width, bitmap.height, size)
            val left = area.left.toFloat()
            val top = area.top.toFloat()
            layers += { _ -> canvas.drawBitmap(layer, left, top, null) }
            staticLayers += layer
        }
        for (mark in marks) {
            if (mark.durationMs == 0L) {
                pending += mark
                continue
            }
            flush(withBands = false)
            val prepared = mark.prepare(size)
            layers += { timeMs -> prepared.drawAt(canvas, timeMs) }
        }
        flush(withBands = true)
        return { timeMs ->
            bitmap.eraseColor(android.graphics.Color.TRANSPARENT)
            layers.forEach { it(timeMs) }
        }
    }

    private val staticLayers = mutableListOf<Bitmap>()

    /** Pixels held by the layers [animator] rendered (bounded-memory check). */
    internal val staticLayerPixels: Long get() = staticLayers.sumOf { it.width.toLong() * it.height }

    /** Frees the layers [animator] rendered once the export finished. */
    fun recycleLayers() {
        staticLayers.forEach { it.recycle() }
        staticLayers.clear()
    }

    private fun drawBands(canvas: Canvas, width: Int, height: Int, size: Size) {
        bands.forEach { caption ->
            val text = caption.text.trim()
            val style = caption.style
            if (style == null) CaptionBand.draw(canvas, width, height, text, caption.position, null)
            else style.prepare(text, size).draw(canvas)
        }
    }

    fun videoFrame(size: VideoSize): Bitmap? =
        if (isEmpty) null else createBitmap(size.width, size.height).also(::drawOn)
}
