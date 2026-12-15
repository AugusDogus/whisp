package whisp.chat.feature.camera.editor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import com.bumptech.glide.gifdecoder.GifDecoder
import com.bumptech.glide.gifdecoder.GifHeaderParser
import com.bumptech.glide.gifdecoder.StandardGifDecoder
import java.nio.ByteBuffer
import kotlin.coroutines.cancellation.CancellationException
import java.util.concurrent.ConcurrentLinkedQueue

/** Preview and export share decoded, composited frames. The encoder can request any timestamp. */
internal class Emote private constructor(private val frames: List<Bitmap>, private val ends: LongArray) {
    constructor(still: Bitmap) : this(listOf(still), longArrayOf())

    private val imageBitmaps: Array<ImageBitmap?> = arrayOfNulls(frames.size)
    val byteCount = frames.sumOf { it.allocationByteCount }
    val durationMs = ends.lastOrNull() ?: 0L
    val animated: Boolean get() = durationMs > 0L

    private fun index(position: Long): Int {
        val pos = ends.binarySearch(position + 1)
        val idx = if (pos < 0) pos.inv() else pos
        return idx.coerceAtMost(frames.lastIndex)
    }

    private fun frameIndex(timeMs: Long): Int =
        if (durationMs == 0L) 0 else index(timeMs.coerceAtLeast(0L) % durationMs)

    fun frame(timeMs: Long): Bitmap = frames[frameIndex(timeMs)]

    /** Cached Compose [ImageBitmap] wrapper so animated rendering allocates zero wrappers per frame. */
    fun imageBitmap(timeMs: Long): ImageBitmap {
        val i = frameIndex(timeMs)
        imageBitmaps[i]?.let { return it }
        val wrapped = frames[i].asImageBitmap()
        imageBitmaps[i] = wrapped
        return wrapped
    }

    fun remainingMs(timeMs: Long): Long {
        if (durationMs == 0L) return Long.MAX_VALUE
        val position = timeMs.coerceAtLeast(0L) % durationMs
        return (ends[index(position)] - position).coerceAtLeast(16L)
    }

    companion object {
        const val MAX_PIXEL_BUDGET = 2 * 1024 * 1024

        /**
         * [onFirstFrame] receives an animated GIF's first frame as soon as it decodes, in the
         * same pass (the still shares that frame's bitmap), so a tile can appear early without
         * decoding frame 0 twice. Display only: the still is never an export.
         *
         * [ensureActive] runs before each frame and may throw [CancellationException] (the
         * caller's coroutine was cancelled), which stops decoding and propagates.
         */
        fun decode(
            bytes: ByteArray,
            animated: Boolean,
            ensureActive: () -> Unit = {},
            onFirstFrame: ((Emote) -> Unit)? = null,
        ): Emote? {
            if (!animated) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth !in 1..512 || bounds.outHeight !in 1..512) return null
                val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.let(::Emote)
            }
            return decodeFrames(bytes, limit = Int.MAX_VALUE, onFirstFrame, ensureActive)
        }

        /**
         * Only the first frame of an animated GIF, shown while the rest decode, so a
         * picker tile appears without waiting for every frame. Same bounds as [decode].
         */
        fun decodeFirstFrame(bytes: ByteArray): Emote? = decodeFrames(bytes, limit = 1)

        private fun decodeFrames(
            bytes: ByteArray,
            limit: Int,
            onFirstFrame: ((Emote) -> Unit)? = null,
            ensureActive: () -> Unit = {},
        ): Emote? {
            return try {
                val parser = GifHeaderParser()
                val header = parser.setData(bytes).parseHeader()
                parser.clear()
                if (header.status != GifDecoder.STATUS_OK || header.width !in 1..512 || header.height !in 1..512 ||
                    header.numFrames !in 2..360 || header.width * header.height * header.numFrames > MAX_PIXEL_BUDGET
                ) return null
                val decoder = StandardGifDecoder(Buffers, header, ByteBuffer.wrap(bytes))
                try {
                    val count = minOf(limit, header.numFrames)
                    val ends = LongArray(count)
                    var duration = 0L
                    val frames = ArrayList<Bitmap>(count)
                    try {
                        for (i in 0 until count) {
                            ensureActive()
                            decoder.advance()
                            val bitmap = decoder.nextFrame ?: return null
                            if (decoder.status != GifDecoder.STATUS_OK) return null
                            duration += decoder.nextDelay.coerceAtLeast(20)
                            ends[i] = duration
                            frames.add(bitmap)
                            if (i == 0 && count > 1) onFirstFrame?.invoke(Emote(bitmap))
                        }
                    } catch (e: CancellationException) {
                        // Nobody waits for these frames. The first may already be on screen as
                        // the published still, so only the later ones are freed now.
                        frames.drop(if (onFirstFrame != null) 1 else 0).forEach(Bitmap::recycle)
                        throw e
                    }
                    if (count == 1) Emote(frames[0]) else Emote(frames, ends)
                } finally {
                    decoder.clear()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                // A malformed CDN frame is a retryable tile failure, never a lost draft.
                null
            }
        }
    }

    /** Thread-safe bounded array pool eliminates megabytes of per-decode GC churn in [StandardGifDecoder]. */
    private object Buffers : GifDecoder.BitmapProvider {
        private val lock = Any()
        private val bytePool = ArrayDeque<ByteArray>(16)
        private val intPool = ArrayDeque<IntArray>(16)

        override fun obtain(width: Int, height: Int, config: Bitmap.Config) = createBitmap(width, height, config)

        override fun obtainByteArray(size: Int): ByteArray = synchronized(lock) {
            val iter = bytePool.iterator()
            while (iter.hasNext()) {
                val candidate = iter.next()
                if (candidate.size == size) {
                    iter.remove()
                    return candidate
                }
            }
            ByteArray(size)
        }

        override fun obtainIntArray(size: Int): IntArray = synchronized(lock) {
            val iter = intPool.iterator()
            while (iter.hasNext()) {
                val candidate = iter.next()
                if (candidate.size == size) {
                    iter.remove()
                    return candidate
                }
            }
            IntArray(size)
        }

        override fun release(bitmap: Bitmap) = bitmap.recycle()

        override fun release(bytes: ByteArray) {
            if (bytes.size > 512 * 1024) return
            synchronized(lock) {
                if (bytePool.size < 16) bytePool.addLast(bytes)
            }
        }

        override fun release(array: IntArray) {
            if (array.size > 256 * 1024) return
            synchronized(lock) {
                if (intPool.size < 16) intPool.addLast(array)
            }
        }
    }
}
