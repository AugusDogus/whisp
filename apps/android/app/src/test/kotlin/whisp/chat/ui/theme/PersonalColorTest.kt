package whisp.chat.ui.theme

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.testing.AvatarFixtures

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class PersonalColorTest {
    private fun turned(hue: SignalHue): Float {
        assertTrue("expected a turned hue, got $hue", hue is SignalHue.Turned)
        return (hue as SignalHue.Turned).hue
    }

    @Test
    fun `a Discord accent wins over the avatar`() {
        val color = PersonalColor.of(accent = 0x1ABC9Cu, avatarUrl = AvatarFixtures.url("parrot"))
        assertEquals(PersonalColor.Accent(0x1ABC9C), color)
        // Teal: OKLCH hue 172, nowhere near the parrot's red-orange.
        assertEquals(172f, turned((color as PersonalColor.Accent).hue), 3f)
    }

    @Test
    fun `without an accent the avatar's dominant color is the hue`() {
        val color = PersonalColor.of(accent = null, avatarUrl = AvatarFixtures.url("parrot"))
        assertEquals(PersonalColor.Avatar(AvatarFixtures.url("parrot")), color)
        val seed = AvatarColor.of(AvatarFixtures.bitmap("parrot"))
        assertTrue("the parrot has a color", seed != null)
        val hue = turned((color as PersonalColor.Avatar).hue(seed))
        // The scarlet macaw's red-orange, moved clear of error red to orange.
        assertTrue("parrot hue $hue", hue in 20f..60f)
        assertEquals(SignalHue.clearOfError(Oklch.of(Color(requireNotNull(seed))).h), hue, 0.01f)
    }

    @Test
    fun `a red source moves clear of error red`() {
        // Discord's red and whisp's own error: orange or raspberry, never the failure color.
        for (red in listOf(0xE74C3C, 0xBA1A1A, 0xFF3B30)) {
            val hue = turned(PersonalColor.Accent(red).hue)
            assertTrue("#%06x at $hue".format(red), hue !in 12.01f..46.99f)
        }
        assertEquals(SignalHue.ERROR_RED.endInclusive, SignalHue.clearOfError(33f))
        assertEquals(SignalHue.ERROR_RED.start, SignalHue.clearOfError(20f))
        // Pink and amber keep their own hue.
        assertEquals(355f, SignalHue.clearOfError(355f))
        assertEquals(70f, SignalHue.clearOfError(70f))
    }

    @Test
    fun `a gray avatar falls back to violet`() {
        assertNull("a black and white photo has no color", AvatarColor.of(AvatarFixtures.bitmap("zebra-mono")))
        val ramp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(ramp)
        repeat(8) { step ->
            val gray = Color(step / 7f, step / 7f, step / 7f)
            canvas.drawRect(step * 8f, 0f, step * 8f + 8f, 64f, Paint().apply { color = gray.toArgb() })
        }
        assertNull(AvatarColor.of(ramp))
        assertEquals(SignalHue.Violet, PersonalColor.Avatar("gray").hue(null))
    }

    @Test
    fun `a near-black accent falls back to violet`() {
        // Discord's dark theme gray, a common banner color: a choice, so it does not fall through to the avatar.
        assertEquals(SignalHue.Violet, PersonalColor.Accent(0x202225).hue)
        assertEquals(SignalHue.Violet, PersonalColor.Accent(0x000000).hue)
        assertEquals(SignalHue.Violet, PersonalColor.Accent(0xFFFFFF).hue)
        assertEquals(SignalHue.Violet, PersonalColor.Accent(0x99AAB5).hue)
    }

    @Test
    fun `no accent and no photo is violet`() {
        assertEquals(PersonalColor.None, PersonalColor.of(null, null))
    }

    @Test
    fun `cache keys change with the accent or the photo`() {
        assertEquals("accent:1abc9c", PersonalColor.Accent(0x1ABC9C).key)
        assertTrue(PersonalColor.Avatar("a").key != PersonalColor.Avatar("b").key)
    }

    /**
     * An accent at every 10 degrees of hue keeps every stop's floor: marks 3:1
     * and white digits 4.5:1, the inks AA (7:1 and more here), light and dark.
     */
    @Test
    fun `every personal hue keeps the contrast floors`() {
        val white = Color.White
        val grouped = Color(0xFFF2F2F7)
        val darkCard = Color(0xFF1C1C1E)
        val black = Color.Black
        for (degrees in 0 until 360 step 10) {
            val accent = Oklch.turn(WhispSignal, degrees - SignalHue.VIOLET_HUE)
            val hue = PersonalColor.Accent(accent.toArgb() and 0xFFFFFF).hue
            val brand = WhispBrand().inSignalHue(hue)
            val light = whispColorScheme(dark = false, contrast = WhispContrast.Standard).inSignalHue(hue)
            val dark = whispColorScheme(dark = true, contrast = WhispContrast.Standard).inSignalHue(hue)
            val at = "at $degrees ($hue)"
            for (surface in listOf(white, grouped, darkCard, black)) {
                assertAtLeast("signal mark on $surface $at", 3f, contrast(brand.signal, surface))
            }
            assertAtLeast("white digits on signal $at", 4.5f, contrast(brand.onSignal, brand.signal))
            assertAtLeast("ring sheen on light $at", 3f, contrast(brand.signalDeep, white))
            assertAtLeast("ring sheen on dark $at", 3f, contrast(brand.signalLight, darkCard))
            assertAtLeast("light ink $at", 4.5f, contrast(light.tertiary, grouped))
            assertAtLeast("dark ink $at", 4.5f, contrast(dark.tertiary, darkCard))
        }
    }

    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    private fun assertAtLeast(what: String, floor: Float, actual: Float) =
        assertTrue("$what is $actual:1, below $floor:1", actual >= floor)
}
