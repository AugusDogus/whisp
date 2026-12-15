package whisp.chat.feature.send

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import whisp.chat.core.MediaKind
import whisp.chat.media.MediaCaptionBurner
import whisp.chat.media.PhotoDecoder
import whisp.chat.media.VideoTranscoder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Native half of `SendStep.Compress`. Throws [IOException] when the media cannot be prepared. */
fun interface MediaCompressor {
    suspend fun compress(kind: MediaKind, sourcePath: String, outputPath: String)
}

/**
 * Photo: upright JPEG, longest edge at most 1280 px, quality 82, no metadata
 * (Bitmap.compress writes none). Video: H.264/AAC MP4 at most 720p with no
 * metadata ([VideoTranscoder]). Runs one compression at a time per process so
 * several queued jobs never hold multiple full-size bitmaps or encoders.
 */
class SerialMediaCompressor(private val context: Context) : MediaCompressor {
    override suspend fun compress(kind: MediaKind, sourcePath: String, outputPath: String) =
        serial.withLock {
            val partial = File("$outputPath.partial")
            try {
                withContext(Dispatchers.IO) { partial.delete() }
                val source = File(sourcePath)
                if (withContext(Dispatchers.IO) { SendArtifacts.contains(source, kind) }) {
                    // Already exported in the send format by this process: keep the exact
                    // bytes instead of decoding and encoding the same media again.
                    withContext(Dispatchers.IO) { source.copyTo(partial, overwrite = true) }
                } else {
                    when (kind) {
                        MediaKind.PHOTO -> withContext(Dispatchers.IO) { asIOException("photo") { photo(source, partial) } }
                        MediaKind.VIDEO -> asIOException("video") { VideoTranscoder.transcode(context, source, partial) }
                    }
                }
                withContext(Dispatchers.IO) {
                    if (partial.length() == 0L) throw IOException("Compression produced an empty file.")
                    FileOutputStream(partial, true).use { it.fd.sync() }
                    if (!partial.renameTo(File(outputPath))) {
                        throw IOException("Could not move the compressed media into place.")
                    }
                }
            } finally {
                withContext(Dispatchers.IO) { partial.delete() }
            }
        }

    /**
     * A corrupt or oversized capture makes decoders and encoders throw runtime
     * errors or run out of memory. Reported as [IOException] so the send records a
     * compression interruption instead of the worker crashing and the job retrying
     * the same failure forever.
     */
    private inline fun asIOException(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw IOException("Not enough memory to compress the $what.", e)
        } catch (e: RuntimeException) {
            throw IOException("The $what could not be compressed: ${e.message}", e)
        }
    }

    private fun photo(source: File, output: File) {
        val upright = PhotoDecoder.decodeUpright(source, maxEdge = MAX_EDGE)
        try {
            FileOutputStream(output).use { stream ->
                if (!upright.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)) {
                    throw IOException("JPEG encoding failed.")
                }
            }
        } finally {
            upright.recycle()
        }
    }

    companion object {
        const val MAX_EDGE = 1280
        const val JPEG_QUALITY = 82

        /** Process-wide: every worker shares one compression slot. */
        private val serial = Mutex()
    }
}

/**
 * Send exports this process rendered directly in the send format ([MediaCaptionBurner]
 * with [whisp.chat.feature.camera.ExportTarget.Send]), identified by the SHA-256 of their
 * bytes. Rust copies a queued file verbatim, so the compressor recognizes it and skips a
 * second, lossy encode. Anything else (raw captures, jobs queued by an earlier launch or
 * app version) is compressed as before. Holds digests only and forgets them on relaunch.
 */
object SendArtifacts {
    private const val LIMIT = 16
    private val digests = ArrayDeque<Pair<String, MediaKind>>()

    fun register(file: File, kind: MediaKind) {
        val digest = digest(file) ?: return
        synchronized(digests) {
            digests.addLast(digest to kind)
            while (digests.size > LIMIT) digests.removeFirst()
        }
    }

    fun contains(file: File, kind: MediaKind): Boolean {
        if (synchronized(digests) { digests.isEmpty() }) return false
        val digest = digest(file) ?: return false
        return synchronized(digests) { digests.any { it.first == digest && it.second == kind } }
    }

    private fun digest(file: File): String? = try {
        val sha = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                sha.update(buffer, 0, read)
            }
        }
        sha.digest().joinToString("") { "%02x".format(it) }
    } catch (_: IOException) {
        null
    }
}
