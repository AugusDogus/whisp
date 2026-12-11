package whisp.chat.feature.friends

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Test

class FriendCodeTest {
    /**
     * The modules the sheet draws decode to the exact link. Read as a pure barcode:
     * this checks the code's content; finding a code in a camera frame is the scanner's job.
     */
    @Test
    fun `the drawn code reads back as the friend link`() {
        val link = "whisp://add/maya.chen_1"
        val matrix = requireNotNull(qrMatrix(link))
        val scale = 4
        val width = matrix.width * scale
        val height = matrix.height * scale
        val pixels = IntArray(width * height) { index ->
            if (matrix[(index % width) / scale, (index / width) / scale]) BLACK else WHITE
        }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(width, height, pixels)))

        assertEquals(link, QRCodeReader().decode(bitmap, mapOf(DecodeHintType.PURE_BARCODE to true)).text)
    }

    private companion object {
        const val BLACK = 0xFF000000.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
    }
}
