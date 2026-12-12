package whisp.chat.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import whisp.chat.testing.Wallpaper

class WhispMeaningTest {
    private val hues = (0 until 360 step 10).map { SignalHue.Turned(it.toFloat()) }

    @Test
    fun surfacesAndActionsNeverFollowTheAccent() {
        for (dark in listOf(false, true)) {
            val brand = whispColorScheme(dark, WhispContrast.Standard)
            val dressed = brand.inSignalHue(SignalHue.of(Wallpaper.Green.accent))
            assertEquals(brand.surface, dressed.surface)
            assertEquals(brand.surfaceContainerHigh, dressed.surfaceContainerHigh)
            assertEquals(brand.onSurface, dressed.onSurface)
            assertEquals(brand.outlineVariant, dressed.outlineVariant)
            assertEquals(brand.primary, dressed.primary)
            assertEquals(brand.onPrimary, dressed.onPrimary)
            assertEquals(brand.secondaryContainer, dressed.secondaryContainer)
            assertTrue("the signal ink follows the accent", brand.tertiary != dressed.tertiary)
        }
    }

    @Test
    fun violetIsTheDesignAsIs() {
        val brand = WhispBrand()
        assertSame(brand, brand.inSignalHue(SignalHue.Violet))
        val scheme = whispColorScheme(dark = false, contrast = WhispContrast.Standard)
        assertSame(scheme, scheme.inSignalHue(SignalHue.Violet))
        // Turning violet to its own hue changes nothing visible.
        val same = brand.signal.inSignalHue(SignalHue.Turned(SignalHue.VIOLET_HUE))
        assertEquals(brand.signal.red, same.red, 0.01f)
        assertEquals(brand.signal.green, same.green, 0.01f)
        assertEquals(brand.signal.blue, same.blue, 0.01f)
    }

    @Test
    fun aGrayAccentKeepsViolet() {
        assertEquals(SignalHue.Violet, SignalHue.of(Color(0xFF777779)))
        assertTrue(SignalHue.of(Wallpaper.Pink.accent) is SignalHue.Turned)
    }

    @Test
    fun wallpaperAccentsLandOnTheirHue() {
        fun hue(wallpaper: Wallpaper) = (SignalHue.of(wallpaper.accent) as SignalHue.Turned).hue
        assertTrue("blue ${hue(Wallpaper.Blue)}", hue(Wallpaper.Blue) in 240f..275f)
        assertTrue("green ${hue(Wallpaper.Green)}", hue(Wallpaper.Green) in 130f..170f)
        assertTrue("pink ${hue(Wallpaper.Pink)}", hue(Wallpaper.Pink) in 340f..360f || hue(Wallpaper.Pink) in 0f..15f)
    }

    /** Every hue keeps the violet design's contrast at every stop (spec 9.6). */
    @Test
    fun everyHueKeepsTheSignalsContrast() {
        val white = Color.White
        val darkCard = Color(0xFF1C1C1E)
        for (hue in hues) {
            val brand = WhispBrand().inSignalHue(hue)
            val at = "at ${hue.hue}"
            // Unread cookie and halo, 3:1 on both themes; white digits on it, 4.5:1.
            assertAtLeast("signal on white $at", 4.5f, contrast(brand.signal, white))
            assertAtLeast("signal on dark $at", 3.4f, contrast(brand.signal, darkCard))
            // The rings' sheen stops, on the surface they are drawn for.
            assertAtLeast("signalDeep on white $at", 7f, contrast(brand.signalDeep, white))
            assertAtLeast("signalLight on dark $at", 7f, contrast(brand.signalLight, darkCard))
            // "New whisp" and "New video" text, one ink.
            val light = whispColorScheme(dark = false, contrast = WhispContrast.Standard).inSignalHue(hue)
            val dark = whispColorScheme(dark = true, contrast = WhispContrast.Standard).inSignalHue(hue)
            assertAtLeast("light ink $at", 7f, contrast(light.tertiary, white))
            assertAtLeast("dark ink $at", 8f, contrast(dark.tertiary, darkCard))
        }
    }

    @Test
    fun contrastStepsFromTheSystemLevel() {
        assertEquals(WhispContrast.Standard, WhispContrast.of(0f))
        assertEquals(WhispContrast.Standard, WhispContrast.of(-1f))
        assertEquals(WhispContrast.Medium, WhispContrast.of(0.5f))
        assertEquals(WhispContrast.High, WhispContrast.of(1f))
    }

    @Test
    fun higherContrastDeepensTheSignalInk() {
        for (hue in listOf<SignalHue>(SignalHue.Violet) + hues) {
            val standard = whispColorScheme(dark = false, contrast = WhispContrast.Standard).inSignalHue(hue).tertiary
            val high = whispColorScheme(dark = false, contrast = WhispContrast.High).inSignalHue(hue).tertiary
            assertTrue("high contrast ink should be darker ($hue)", high.luminance() < standard.luminance())
        }
    }

    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    private fun assertAtLeast(what: String, floor: Float, actual: Float) =
        assertTrue("$what is $actual:1, below $floor:1", actual >= floor)
}
