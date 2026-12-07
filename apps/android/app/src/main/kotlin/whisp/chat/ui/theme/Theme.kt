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
import androidx.compose.ui.platform.LocalContext

/**
 * whisp theme: Material 3 Expressive with the expressive motion scheme.
 *
 * Surfaces follow the wallpaper's dynamic color on Android 12+; meaning never does
 * (spec 2.2). The primary roles (unread text, selection, filled CTAs, switches,
 * progress) and the tertiary roles (video) always come from whisp's ember scheme,
 * so "new" is ember on a blue or green phone too. Without dynamic color the whole
 * scheme is ember. Medium and high system contrast pick whisp's contrast schemes.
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

/** whisp's own ember scheme at [contrast]. */
fun whispColorScheme(dark: Boolean, contrast: WhispContrast): ColorScheme = when (contrast) {
    WhispContrast.Standard -> if (dark) WhispDarkColors else WhispLightColors
    WhispContrast.Medium -> if (dark) WhispDarkMediumContrastColors else WhispLightMediumContrastColors
    WhispContrast.High -> if (dark) WhispDarkHighContrastColors else WhispLightHighContrastColors
}

/**
 * This (wallpaper) scheme with whisp's meaning roles from [brand]: the primary
 * family (ember: unread, new, selection, CTAs) and the tertiary family (video
 * violet). Surfaces, neutrals, outlines and the secondary family stay the
 * wallpaper's, so the app still sits in the phone's palette.
 */
fun ColorScheme.withWhispMeaning(brand: ColorScheme): ColorScheme = copy(
    primary = brand.primary,
    onPrimary = brand.onPrimary,
    primaryContainer = brand.primaryContainer,
    onPrimaryContainer = brand.onPrimaryContainer,
    inversePrimary = brand.inversePrimary,
    primaryFixed = brand.primaryFixed,
    primaryFixedDim = brand.primaryFixedDim,
    onPrimaryFixed = brand.onPrimaryFixed,
    onPrimaryFixedVariant = brand.onPrimaryFixedVariant,
    tertiary = brand.tertiary,
    onTertiary = brand.onTertiary,
    tertiaryContainer = brand.tertiaryContainer,
    onTertiaryContainer = brand.onTertiaryContainer,
    tertiaryFixed = brand.tertiaryFixed,
    tertiaryFixedDim = brand.tertiaryFixedDim,
    onTertiaryFixed = brand.onTertiaryFixed,
    onTertiaryFixedVariant = brand.onTertiaryFixedVariant,
)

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

/** whisp's ember, the iOS app's accent (AccentColor, light appearance). */
val Ember = Color(0xFFF96A3E)

/** Discord's brand color for the sign-in button. */
val DiscordBlurple = Color(0xFF5865F2)
