package whisp.chat.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.IOException
import kotlin.math.max

/** Decodes captures upright (EXIF rotation and mirroring applied) and bounded in size. */
object PhotoDecoder {
    /**
     * Returns an upright bitmap whose longest edge is at most [maxEdge]. Decodes with
     * subsampling so a large capture never needs a full-size bitmap.
     */
    fun decodeUpright(source: File, maxEdge: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("The photo could not be decoded.")
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
        val original = BitmapFactory.decodeFile(source.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IOException("The photo could not be decoded.")
        val exif = ExifInterface(source)
        val scale = minOf(1f, maxEdge.toFloat() / max(original.width, original.height))
        val matrix = Matrix().apply {
            if (exif.isFlipped) postScale(-1f, 1f)
            postRotate(exif.rotationDegrees.toFloat())
            postScale(scale, scale)
        }
        if (matrix.isIdentity) return original
        val upright = Bitmap.createBitmap(original, 0, 0, original.width, original.height, matrix, true)
        if (upright !== original) original.recycle()
        return upright
    }
}
