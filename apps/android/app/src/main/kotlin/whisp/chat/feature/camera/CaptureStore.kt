package whisp.chat.feature.camera

import java.io.File
import java.util.UUID

/**
 * Private, non-backed-up home for photos between capture and `enqueueSend`
 * (which copies them into the send journal). Nothing here outlives a send or a
 * discard; [clear] removes leftovers from a crash.
 */
class CaptureStore(private val directory: File) {
    fun newFile(): File {
        directory.mkdirs()
        return File(directory, "capture-${UUID.randomUUID()}.jpg")
    }

    fun delete(file: File) {
        if (file.parentFile == directory) file.delete()
    }

    fun clear(keep: File? = null) {
        directory.listFiles()?.forEach { if (it != keep) it.delete() }
    }
}
