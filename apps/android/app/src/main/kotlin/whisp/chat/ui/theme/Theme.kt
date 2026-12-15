package whisp.chat.ui.theme

import android.app.UiModeManager
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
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
 * Surfaces and actions are always whisp's: brand neutrals, near-black and
 * near-white buttons. Nothing tints them (spec 2.2). Only the "waiting for
 * you" accent takes a hue, from [rememberSignalHue], its one source: by
 * default the signed-in person's own color ([PersonalColor]), or with "Match
 * my wallpaper" the system accent (dynamic color, Android 12+). Either way it
 * is tone-mapped so every stop keeps its contrast ([SignalHue]), and a gray
 * source is whisp violet. Medium and high system contrast pick whisp's
 * contrast schemes.
 */
@Composable
fun WhispTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    /** Whether [SignalColor.Wallpaper] may read the system accent; tests turn it off. */
    dynamicColor: Boolean = true,
    /** Freezes ambient motion; screenshot tests pass true. Defaults to the system setting. */
    reduceMotion: Boolean = systemReduceMotion(),
    contrast: WhispContrast = systemContrast(),
    signal: SignalColor = SignalColor.Personal(SignalHue.Violet),
    /**
     * The system accent [SignalColor.Wallpaper] follows: tone 50 of the
     * wallpaper's primary palette. Tests pass one generated from a seed. Null
     * reads the system's when [dynamicColor] is on.
     */
    accent: Color? = null,
    content: @Composable () -> Unit,
) {
    val hue = rememberSignalHue(signal, dynamicColor, accent)
    val colorScheme = remember(darkTheme, contrast, hue) { whispColorScheme(darkTheme, contrast).inSignalHue(hue) }
    val motionScheme = remember { MotionScheme.expressive() }
    ProvideWhispLocals(reduceMotion, contrast, hue) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            motionScheme = motionScheme,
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

/** whisp's violet signal (oklch 0.57 0.20 292): new whisps are waiting. Notifications keep it on every phone. */
val WhispSignal = Color(0xFF7E57E1)
