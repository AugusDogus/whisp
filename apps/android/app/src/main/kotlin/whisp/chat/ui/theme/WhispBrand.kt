package whisp.chat.ui.theme

import android.provider.Settings
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode

/**
 * Colors that carry whisp's meaning. Dusk: whisp is monochrome, and one violet
 * drawn from the brand hue (oklch 285.9) means "waiting for you". Photos are
 * violet, videos a second tone of the same family, orchid. Under dynamic color
 * the signal family turns to the system accent's hue ([inSignalHue]); the
 * defaults here are the violet design. Only the burn keeps real fire.
 */
@Immutable
data class WhispBrand(
    /** oklch(0.57 0.20 292): unread cookie and halo, count badges. 4.84:1 on white, 3.51:1 on #1C1C1E. */
    val signal: Color = Color(0xFF7E57E1),
    /** oklch(0.74 0.13 292): the unread ring's sheen stop on dark surfaces (7.13:1 on #1C1C1E). */
    val signalLight: Color = Color(0xFFAD9BF6),
    /** oklch(0.48 0.20 292): the unread ring's sheen stop on light surfaces (7.2:1 on white). */
    val signalDeep: Color = Color(0xFF6539C2),
    /** Digits and glyphs on [signal] (4.84:1) and [video] (4.91:1). */
    val onSignal: Color = Color.White,
    /** oklch(0.57 0.19 318), orchid: video cookie, halo and badge. 3.46:1 on #1C1C1E. */
    val video: Color = Color(0xFFA449BE),
    /** oklch(0.74 0.13 318): the video ring's sheen stop on dark surfaces. */
    val videoLight: Color = Color(0xFFCD90E0),
    /** oklch(0.48 0.18 318): the video ring's sheen stop on light surfaces. */
    val videoDeep: Color = Color(0xFF85309D),
    /** "New video" text on light surfaces (7.22:1 on white). */
    val videoInkLight: Color = Color(0xFF85309D),
    /** "New video" text on dark surfaces (8.15:1 on #1C1C1E). */
    val videoInkDark: Color = Color(0xFFD5A1E5),
    /** The burn's real fire: glow and sparks. Only the burn-away uses it. */
    val fireEmber: Color = Color(0xFFF96A3E),
    /** The burn's hot edge. */
    val fireFlare: Color = Color(0xFFFFB38A),
    /** oklch(0.15 0.005 285.9): the camera, review and viewer base. */
    val ink: Color = Color(0xFF0B0B0D),
)

internal val LocalWhispBrand = staticCompositionLocalOf { WhispBrand() }

/** The signal's hue: violet, or the system accent's under dynamic color. */
internal val LocalSignalHue = staticCompositionLocalOf<SignalHue> { SignalHue.Violet }

/** The system contrast step; rings thicken above standard (spec 9.6). */
internal val LocalWhispContrast = staticCompositionLocalOf { WhispContrast.Standard }

/**
 * True when the system turned animations off (animator duration scale 0) or a
 * screenshot test asked for a frozen frame: infinite transitions stop, morphs
 * snap, shared elements crossfade and the burn becomes a short fade.
 */
val LocalReduceMotion = staticCompositionLocalOf { false }

/** whisp's own tokens, next to [MaterialTheme]. */
object WhispTheme {
    val brand: WhispBrand
        @Composable @ReadOnlyComposable
        get() = LocalWhispBrand.current

    /** Whether decorative motion may run: off with reduce motion and in previews/tests. */
    val ambientMotion: Boolean
        @Composable @ReadOnlyComposable
        get() = !LocalReduceMotion.current && !LocalInspectionMode.current

    val contrast: WhispContrast
        @Composable @ReadOnlyComposable
        get() = LocalWhispContrast.current

    /** Unread photo text: the scheme's tertiary, the signal ink at the current contrast. */
    val signalInk: Color
        @Composable @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.tertiary

    /** Unread video text: the video ink for the surface it sits on. */
    val videoInk: Color
        @Composable @ReadOnlyComposable
        get() = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) brand.videoInkDark else brand.videoInkLight
}

/** Animations off in developer options / accessibility (remove animations). */
@Composable
@ReadOnlyComposable
internal fun systemReduceMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    return Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
}

/**
 * The always-dark scope for camera, review, send sheet and viewer: whisp's
 * dark scheme, so media sits on the same ink everywhere, with the signal in
 * the theme's hue.
 */
@Composable
fun WhispDarkScope(content: @Composable () -> Unit) {
    MaterialExpressiveTheme(
        colorScheme = whispColorScheme(dark = true, contrast = LocalWhispContrast.current).inSignalHue(LocalSignalHue.current),
        motionScheme = MotionScheme.expressive(),
        typography = MaterialTheme.typography,
        content = content,
    )
}

@Composable
internal fun ProvideWhispLocals(
    reduceMotion: Boolean,
    contrast: WhispContrast,
    hue: SignalHue,
    content: @Composable () -> Unit,
) {
    val brand = remember(hue) { WhispBrand().inSignalHue(hue) }
    CompositionLocalProvider(
        LocalWhispBrand provides brand,
        LocalSignalHue provides hue,
        LocalReduceMotion provides reduceMotion,
        LocalWhispContrast provides contrast,
        content = content,
    )
}
