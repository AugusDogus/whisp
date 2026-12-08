package whisp.chat.ui.theme

import android.app.UiModeManager
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext

/**
 * whisp theme: Material 3 Expressive with the expressive motion scheme.
 *
 * Surfaces lean toward the wallpaper's dynamic color on Android 12+; meaning never
 * does (spec 2.2). Every accent family (monochrome actions and selection, the
 * neutral tonal fills, the violet signal) always comes from whisp's scheme, so "new" is
 * violet on a blue or green phone too, and nothing reads as a second product (see
 * [withWhispMeaning]). Without dynamic color the whole scheme is whisp's Dusk. Medium and high system contrast pick whisp's contrast schemes.
 */
@Composable
fun WhispTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    /** Freezes ambient motion; screenshot tests pass true. Defaults to the system setting. */
    reduceMotion: Boolean = systemReduceMotion(),
    contrast: WhispContrast = systemContrast(),
    /** The wallpaper scheme to dress with whisp's meaning; tests pass a fixture. Null reads the system's. */
    wallpaper: ColorScheme? = null,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val brand = whispColorScheme(darkTheme, contrast)
    val surfaces = wallpaper ?: when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        else -> null
    }
    val colorScheme = surfaces?.withWhispMeaning(brand) ?: brand
    ProvideWhispLocals(reduceMotion, contrast) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            motionScheme = MotionScheme.expressive(),
            content = content,
        )
    }
}

/** The system contrast setting (API 34+), in whisp's three steps. */
enum class WhispContrast {
    Standard,
    Medium,
    High,
    ;

    companion object {
        /** [UiModeManager.getContrast]: -1..1, where 0 is standard, 0.5 medium and 1 high. */
        fun of(level: Float): WhispContrast = when {
            level >= 0.75f -> High
            level >= 0.25f -> Medium
            else -> Standard
        }
    }
}

/** whisp's own Dusk scheme at [contrast]. */
fun whispColorScheme(dark: Boolean, contrast: WhispContrast): ColorScheme = when (contrast) {
    WhispContrast.Standard -> if (dark) WhispDarkColors else WhispLightColors
    WhispContrast.Medium -> if (dark) WhispDarkMediumContrastColors else WhispLightMediumContrastColors
    WhispContrast.High -> if (dark) WhispDarkHighContrastColors else WhispLightHighContrastColors
}

/**
 * This (wallpaper) scheme dressed as whisp, so a blue or green phone still looks
 * like one product:
 * - Meaning is exactly whisp's: the primary family (monochrome: selection,
 *   CTAs), the secondary family (the neutral tonal fills of buttons, badges and
 *   chips) and the tertiary family (the violet signal ink).
 * - Surfaces, neutrals and outlines are harmonized: each role sits [WallpaperShare]
 *   of the way from whisp's brand neutral to the wallpaper's, at the same tone, so
 *   the phone's palette tints the paper without fighting the violet signal.
 */
fun ColorScheme.withWhispMeaning(brand: ColorScheme): ColorScheme {
    fun neutral(wallpaper: Color, whisp: Color) = lerp(whisp, wallpaper, WallpaperShare)
    return brand.copy(
        background = neutral(background, brand.background),
        onBackground = neutral(onBackground, brand.onBackground),
        surface = neutral(surface, brand.surface),
        onSurface = neutral(onSurface, brand.onSurface),
        surfaceVariant = neutral(surfaceVariant, brand.surfaceVariant),
        onSurfaceVariant = neutral(onSurfaceVariant, brand.onSurfaceVariant),
        inverseSurface = neutral(inverseSurface, brand.inverseSurface),
        inverseOnSurface = neutral(inverseOnSurface, brand.inverseOnSurface),
        outline = neutral(outline, brand.outline),
        outlineVariant = neutral(outlineVariant, brand.outlineVariant),
        surfaceBright = neutral(surfaceBright, brand.surfaceBright),
        surfaceDim = neutral(surfaceDim, brand.surfaceDim),
        surfaceContainerLowest = neutral(surfaceContainerLowest, brand.surfaceContainerLowest),
        surfaceContainerLow = neutral(surfaceContainerLow, brand.surfaceContainerLow),
        surfaceContainer = neutral(surfaceContainer, brand.surfaceContainer),
        surfaceContainerHigh = neutral(surfaceContainerHigh, brand.surfaceContainerHigh),
        surfaceContainerHighest = neutral(surfaceContainerHighest, brand.surfaceContainerHighest),
    )
}

/** How much of the wallpaper's hue whisp's neutrals take under dynamic color. */
internal const val WallpaperShare = 0.4f

/** The system contrast level, followed live (API 34+); standard before that. */
@Composable
fun systemContrast(): WhispContrast {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return WhispContrast.Standard
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(UiModeManager::class.java) } ?: return WhispContrast.Standard
    var level by remember(manager) { mutableFloatStateOf(manager.contrast) }
    DisposableEffect(manager) {
        val listener = UiModeManager.ContrastChangeListener { level = it }
        manager.addContrastChangeListener(context.mainExecutor, listener)
        onDispose { manager.removeContrastChangeListener(listener) }
    }
    return WhispContrast.of(level)
}

/** whisp's violet signal (oklch 0.57 0.20 292): new whisps are waiting. */
val WhispSignal = Color(0xFF7E57E1)

/** Discord's brand color for the sign-in button. */
val DiscordBlurple = Color(0xFF5865F2)
