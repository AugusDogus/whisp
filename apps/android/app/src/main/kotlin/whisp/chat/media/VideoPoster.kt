package whisp.chat.media

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/** A video's first frame, for a thumbnail (the send sheet's capture preview). */
object VideoPoster {
    /** Extractions tried before the thumbnail stays empty. */
    const val ATTEMPTS = 3

    private const val RETRY_DELAY_MS = 400L

    /**
     * [file]'s first frame, scaled so its short side still covers a [sizePx] square
     * tile (up to a 3:1 frame), or null when it cannot be read.
     * Extraction can time out while a player holds the decoder (the review plays
     * the same clip underneath), so it is tried [ATTEMPTS] times.
     */
    suspend fun firstFrame(file: File, sizePx: Int): Bitmap? = withContext(Dispatchers.IO) {
        retrying {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                val bound = sizePx * 3
                retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, bound, bound)
            } finally {
                retriever.release()
            }
        }
    }

    /** Runs [extract] until it gives a frame, up to [ATTEMPTS] times; a throw counts as no frame. */
    internal suspend fun retrying(extract: () -> Bitmap?): Bitmap? {
        repeat(ATTEMPTS) { attempt ->
            if (attempt > 0) delay(RETRY_DELAY_MS)
            val frame = try {
                extract()
            } catch (e: RuntimeException) {
                // An unreadable frame only costs the preview.
                null
            }
            if (frame != null) return frame
        }
        return null
    }
}
