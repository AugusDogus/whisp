package whisp.chat.feature.camera

import whisp.chat.core.MediaKind
import java.io.File
import java.util.UUID

/**
 * Private, non-backed-up home for captures between the shutter and `enqueueSend`
 * (which copies them into the send journal). Nothing here outlives a send or a
 * discard; [clear] removes leftovers from a crash.
 */
class CaptureStore(private val directory: File) {
    fun newFile(kind: MediaKind): File {
        directory.mkdirs()
        val extension = when (kind) {
            MediaKind.PHOTO -> "jpg"
            MediaKind.VIDEO -> "mp4"
        }
        return File(directory, "capture-${UUID.randomUUID()}.$extension")
    }

    fun delete(file: File) {
        if (file.parentFile == directory) file.delete()
    }

    fun clear(keep: File? = null) {
        directory.listFiles()?.forEach { if (it != keep) it.delete() }
    }
}
