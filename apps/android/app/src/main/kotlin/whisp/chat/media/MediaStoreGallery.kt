package whisp.chat.media

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import whisp.chat.core.MediaKind
import whisp.chat.feature.camera.MediaGallery
import java.io.File
import java.io.IOException

/**
 * Saves into the shared photo library under Pictures/whisp or Movies/whisp.
 * MediaStore needs no permission for files an app adds itself (Android 10+).
 */
class MediaStoreGallery(context: Context) : MediaGallery {
    private val resolver = context.applicationContext.contentResolver

    override suspend fun save(file: File, kind: MediaKind) = withContext(Dispatchers.IO) {
        val (collection, mimeType, folder) = when (kind) {
            MediaKind.PHOTO -> Triple(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), "image/jpeg", "Pictures/whisp")
            MediaKind.VIDEO -> Triple(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), "video/mp4", "Movies/whisp")
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "whisp-${System.currentTimeMillis()}.${file.extension}")
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(collection, values) ?: throw IOException("The photo library refused a new $mimeType item")
        } catch (e: SecurityException) {
            throw IOException("The photo library refused the insert", e)
        }
        try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("The photo library item $uri could not be opened")
            output.use { stream -> file.inputStream().use { it.copyTo(stream) } }
            val published = resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            if (published == 0) throw IOException("The photo library could not publish the saved item")
        } catch (e: IOException) {
            resolver.delete(uri, null, null)
            throw e
        } catch (e: SecurityException) {
            resolver.delete(uri, null, null)
            throw IOException("The photo library refused the write", e)
        }
        Unit
    }
}
