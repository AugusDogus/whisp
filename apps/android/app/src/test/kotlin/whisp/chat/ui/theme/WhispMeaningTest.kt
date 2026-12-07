package whisp.chat.ui.theme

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
    fun surfacesKeepTheWallpaper() {
        val dressed = WallpaperGreenLight.withWhispMeaning(WhispLightColors)
        assertEquals(WallpaperGreenLight.surface, dressed.surface)
        assertEquals(WallpaperGreenLight.surfaceContainer, dressed.surfaceContainer)
        assertEquals(WallpaperGreenLight.onSurfaceVariant, dressed.onSurfaceVariant)
        assertEquals(WallpaperGreenLight.secondaryContainer, dressed.secondaryContainer)
        assertEquals(WallpaperGreenLight.outlineVariant, dressed.outlineVariant)
    }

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
