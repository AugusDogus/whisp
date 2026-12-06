package whisp.chat.feature.send

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import whisp.chat.core.MediaKind
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.max

/** Native half of `SendStep.Compress`. Throws [IOException] when the media cannot be prepared. */
fun interface MediaCompressor {
    suspend fun compress(kind: MediaKind, sourcePath: String, outputPath: String)
}

/**
 * Photo: upright JPEG, longest edge at most 1280 px, quality 82, no metadata
 * (Bitmap.compress writes none). Runs one compression at a time per process so
 * several queued jobs never hold multiple full-size bitmaps.
 */
object SerialMediaCompressor : MediaCompressor {
    private const val MAX_EDGE = 1280f
    private const val JPEG_QUALITY = 82
    private const val DECODE_EDGE = 2560

    private val serial = Mutex()

    override suspend fun compress(kind: MediaKind, sourcePath: String, outputPath: String) =
        serial.withLock {
            withContext(Dispatchers.IO) {
                val partial = File("$outputPath.partial")
                partial.delete()
                try {
                    when (kind) {
                        MediaKind.PHOTO -> asIOException { photo(File(sourcePath), partial) }
                        MediaKind.VIDEO -> throw IOException("Video whisps are not supported on Android yet.")
                    }
                    if (partial.length() == 0L) throw IOException("Compression produced an empty file.")
                    FileOutputStream(partial, true).use { it.fd.sync() }
                    if (!partial.renameTo(File(outputPath))) {
                        throw IOException("Could not move the compressed photo into place.")
                    }
                } finally {
                    partial.delete()
                }
            }
        }

    /**
     * A corrupt or oversized capture makes BitmapFactory, ExifInterface or
     * createBitmap throw runtime errors or run out of memory. Reported as
     * [IOException] so the send records a compression interruption instead of the
     * worker crashing and the job retrying the same failure forever.
     */
    private inline fun asIOException(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw IOException("Not enough memory to compress the photo.", e)
        } catch (e: RuntimeException) {
            throw IOException("The captured photo could not be compressed: ${e.message}", e)
        }
    }

    private fun photo(source: File, output: File) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IOException("The captured photo could not be decoded.")
        }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= DECODE_EDGE) sample *= 2
        val original = BitmapFactory.decodeFile(source.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IOException("The captured photo could not be decoded.")
        try {
            val exif = ExifInterface(source)
            val scale = minOf(1f, MAX_EDGE / max(original.width, original.height))
            val matrix = Matrix().apply {
                if (exif.isFlipped) postScale(-1f, 1f)
                postRotate(exif.rotationDegrees.toFloat())
                postScale(scale, scale)
            }
            val upright = Bitmap.createBitmap(original, 0, 0, original.width, original.height, matrix, true)
            try {
                FileOutputStream(output).use { stream ->
                    if (!upright.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)) {
                        throw IOException("JPEG encoding failed.")
                    }
                }
            } finally {
                if (upright !== original) upright.recycle()
            }
        } finally {
            original.recycle()
        }
    }
}
