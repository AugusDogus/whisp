package whisp.chat.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/**
 * whisp theme: Material 3 Expressive with the expressive motion scheme. Uses the
 * wallpaper's dynamic color on Android 12+ by default, and whisp's ember scheme
 * otherwise.
 */
@Composable
fun WhispTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> WhispDarkColors
        else -> WhispLightColors
    }
    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}

/** whisp's ember, the iOS app's accent (AccentColor, light appearance). */
val Ember = Color(0xFFF96A3E)

/** Discord's brand color for the sign-in button. */
val DiscordBlurple = Color(0xFF5865F2)

// Material Color Utilities SchemeContent from the ember seed #F96A3E, so
// primaryContainer is exactly the brand ember in both themes.
internal val WhispLightColors: ColorScheme = lightColorScheme(
    primary = Color(0xFFAC3409),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFF96A3E),
    onPrimaryContainer = Color(0xFF5D1500),
    inversePrimary = Color(0xFFFFB59F),
    secondary = Color(0xFF904B36),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFEA58B),
    onSecondaryContainer = Color(0xFF783825),
    tertiary = Color(0xFF725C00),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFCBA822),
    onTertiaryContainer = Color(0xFF4E3E00),
    background = Color(0xFFFFF8F6),
    onBackground = Color(0xFF251815),
    surface = Color(0xFFFFF8F6),
    onSurface = Color(0xFF251815),
    surfaceVariant = Color(0xFFFEDBD1),
    onSurfaceVariant = Color(0xFF59413A),
    surfaceTint = Color(0xFFAC3409),
    inverseSurface = Color(0xFF3C2D29),
    inverseOnSurface = Color(0xFFFFEDE8),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF93000A),
    outline = Color(0xFF8D7169),
    outlineVariant = Color(0xFFE1BFB6),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFFF8F6),
    surfaceDim = Color(0xFFEDD5CE),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFF1ED),
    surfaceContainer = Color(0xFFFFE9E4),
    surfaceContainerHigh = Color(0xFFFCE3DC),
    surfaceContainerHighest = Color(0xFFF6DDD7),
    primaryFixed = Color(0xFFFFDBD1),
    primaryFixedDim = Color(0xFFFFB59F),
    onPrimaryFixed = Color(0xFF3A0A00),
    onPrimaryFixedVariant = Color(0xFF862300),
    secondaryFixed = Color(0xFFFFDBD1),
    secondaryFixedDim = Color(0xFFFFB59F),
    onSecondaryFixed = Color(0xFF3A0A00),
    onSecondaryFixedVariant = Color(0xFF733421),
    tertiaryFixed = Color(0xFFFFE07F),
    tertiaryFixedDim = Color(0xFFE8C33E),
    onTertiaryFixed = Color(0xFF231B00),
    onTertiaryFixedVariant = Color(0xFF564500),
)

internal val WhispDarkColors: ColorScheme = darkColorScheme(
    primary = Color(0xFFFFB59F),
    onPrimary = Color(0xFF5F1600),
    primaryContainer = Color(0xFFF96A3E),
    onPrimaryContainer = Color(0xFF5D1500),
    inversePrimary = Color(0xFFAC3409),
    secondary = Color(0xFFFFB59F),
    onSecondary = Color(0xFF561F0D),
    secondaryContainer = Color(0xFF733421),
    onSecondaryContainer = Color(0xFFF79F85),
    tertiary = Color(0xFFE9C33E),
    onTertiary = Color(0xFF3C2F00),
    tertiaryContainer = Color(0xFFCBA822),
    onTertiaryContainer = Color(0xFF4E3E00),
    background = Color(0xFF1C100D),
    onBackground = Color(0xFFF6DDD7),
    surface = Color(0xFF1C100D),
    onSurface = Color(0xFFF6DDD7),
    surfaceVariant = Color(0xFF59413A),
    onSurfaceVariant = Color(0xFFE1BFB6),
    surfaceTint = Color(0xFFFFB59F),
    inverseSurface = Color(0xFFF6DDD7),
    inverseOnSurface = Color(0xFF3C2D29),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFFA88A82),
    outlineVariant = Color(0xFF59413A),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF453631),
    surfaceDim = Color(0xFF1C100D),
    surfaceContainerLowest = Color(0xFF170B08),
    surfaceContainerLow = Color(0xFF251815),
    surfaceContainer = Color(0xFF2A1C19),
    surfaceContainerHigh = Color(0xFF352723),
    surfaceContainerHighest = Color(0xFF40312D),
    primaryFixed = Color(0xFFFFDBD1),
    primaryFixedDim = Color(0xFFFFB59F),
    onPrimaryFixed = Color(0xFF3A0A00),
    onPrimaryFixedVariant = Color(0xFF862300),
    secondaryFixed = Color(0xFFFFDBD1),
    secondaryFixedDim = Color(0xFFFFB59F),
    onSecondaryFixed = Color(0xFF3A0A00),
    onSecondaryFixedVariant = Color(0xFF733421),
    tertiaryFixed = Color(0xFFFFE07F),
    tertiaryFixedDim = Color(0xFFE8C33E),
    onTertiaryFixed = Color(0xFF231B00),
    onTertiaryFixedVariant = Color(0xFF564500),
)
