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
     * The code as the sheet draws it (dots, eyes, the flame's hole left white)
     * reads back as the exact link, finding the code the way a scanner does.
     */
    @Test
    fun `the drawn code reads back as the friend link`() {
        for (link in listOf("whisp://add/maya.chen_1", "whisp://add/" + "a".repeat(32))) {
            val code = requireNotNull(FriendQr.of(link))
            val scale = 10
            val side = (code.size + 2 * FriendQr.QUIET) * scale
            val pixels = IntArray(side * side) { index ->
                val px = index % side / scale.toFloat() - FriendQr.QUIET
                val py = index / side / scale.toFloat() - FriendQr.QUIET
                if (drawn(code, px, py)) BLACK else WHITE
            }
            val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels)))

            assertEquals(link, QRCodeReader().decode(bitmap, mapOf(DecodeHintType.TRY_HARDER to true)).text)
        }
    }

    /** Whether the point ([x], [y]), in modules, is black: a dot, or an eye's ring or center. */
    private fun drawn(code: FriendQr, x: Float, y: Float): Boolean {
        if (x < 0 || y < 0 || x >= code.size || y >= code.size) return false
        val mx = x.toInt()
        val my = y.toInt()
        val eye = code.eyes.firstOrNull { (ex, ey) -> mx - ex in 0 until 7 && my - ey in 0 until 7 }
        if (eye != null) {
            val ex = mx - eye.first
            val ey = my - eye.second
            val ring = ex == 0 || ey == 0 || ex == 6 || ey == 6
            return ring || (ex in 2..4 && ey in 2..4)
        }
        val dx = x - mx - 0.5f
        val dy = y - my - 0.5f
        return code.dot(mx, my) && dx * dx + dy * dy <= (FriendQr.DOT / 2) * (FriendQr.DOT / 2)
    }

    private companion object {
        const val BLACK = 0xFF000000.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
    }
}
