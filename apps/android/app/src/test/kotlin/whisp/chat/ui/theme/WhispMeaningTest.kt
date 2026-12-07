package whisp.chat.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Test
import whisp.chat.testing.WallpaperBlueDark
import whisp.chat.testing.WallpaperBlueLight
import whisp.chat.testing.WallpaperGreenLight

class WhispMeaningTest {
    @Test
    fun meaningRolesNeverFollowTheWallpaper() {
        val dressed = WallpaperBlueLight.withWhispMeaning(WhispLightColors)
        assertEquals(WhispLightColors.primary, dressed.primary)
        assertEquals(WhispLightColors.onPrimary, dressed.onPrimary)
        assertEquals(WhispLightColors.primaryContainer, dressed.primaryContainer)
        assertEquals(WhispLightColors.tertiary, dressed.tertiary)
        assertEquals(WhispLightColors.tertiaryContainer, dressed.tertiaryContainer)
        val dark = WallpaperBlueDark.withWhispMeaning(WhispDarkColors)
        assertEquals(WhispDarkColors.primary, dark.primary)
        assertEquals(WhispDarkColors.inversePrimary, dark.inversePrimary)
    }

    @Test
    fun tonalFillsAreWhispsOnAnyWallpaper() {
        // Buttons, badges and chips in secondaryContainer must not turn blue-gray beside the ember.
        val dressed = WallpaperGreenLight.withWhispMeaning(WhispLightColors)
        assertEquals(WhispLightColors.secondary, dressed.secondary)
        assertEquals(WhispLightColors.secondaryContainer, dressed.secondaryContainer)
        assertEquals(WhispLightColors.onSecondaryContainer, dressed.onSecondaryContainer)
    }

    @Test
    fun surfacesLeanTowardTheWallpaperAtTheSameTone() {
        val dressed = WallpaperGreenLight.withWhispMeaning(WhispLightColors)
        for ((name, wallpaper, whisp, result) in listOf(
            Quad("surface", WallpaperGreenLight.surface, WhispLightColors.surface, dressed.surface),
            Quad("surfaceContainerHigh", WallpaperGreenLight.surfaceContainerHigh, WhispLightColors.surfaceContainerHigh, dressed.surfaceContainerHigh),
            Quad("outlineVariant", WallpaperGreenLight.outlineVariant, WhispLightColors.outlineVariant, dressed.outlineVariant),
        )) {
            assertEquals("$name is between whisp's and the wallpaper's", lerp(whisp, wallpaper, WallpaperShare), result)
            assert(result != whisp && result != wallpaper) { "$name should be a blend" }
        }
        // Text on surfaces keeps its contrast: both ends are dark on light paper.
        assert(dressed.onSurface.luminance() < 0.05f)
    }

    private data class Quad(val name: String, val wallpaper: Color, val whisp: Color, val result: Color)

    @Test
    fun contrastStepsFromTheSystemLevel() {
        assertEquals(WhispContrast.Standard, WhispContrast.of(0f))
        assertEquals(WhispContrast.Standard, WhispContrast.of(-1f))
        assertEquals(WhispContrast.Medium, WhispContrast.of(0.5f))
        assertEquals(WhispContrast.High, WhispContrast.of(1f))
    }

    @Test
    fun higherContrastDeepensEmberText() {
        // Ember text on white gets darker with each step (primary tone 40, then lower).
        val standard = whispColorScheme(dark = false, contrast = WhispContrast.Standard).primary
        val high = whispColorScheme(dark = false, contrast = WhispContrast.High).primary
        assert(high.luminance() < standard.luminance()) { "high contrast primary should be darker" }
    }
}
