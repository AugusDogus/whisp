package whisp.chat.ui.theme

import android.provider.Settings
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode

/**
 * Colors that carry whisp's meaning and never follow the wallpaper: ember means
 * "unseen and waiting" on every phone. Surfaces keep Material You; these do not.
 */
@Immutable
data class WhispBrand(
    /** Unread cookie fill and halo, count badge fill, recording accent. Never under white text. */
    val ember: Color = Color(0xFFF96A3E),
    /** Digits and glyphs on [ember] (6.16:1). */
    val onEmber: Color = Color(0xFF2A0E04),
    /** Filled CTAs with white bold labels (4.29:1, large text only). */
    val emberCta: Color = Color(0xFFD9481F),
    /** Halo gradient stop, burn edge, fuse spark. Decorative. */
    val flare: Color = Color(0xFFFFB38A),
    /** Video cookie, halo and badge; white digits on it (5.07:1). */
    val video: Color = Color(0xFF7C5CBF),
    /** The camera, review and viewer base. */
    val ink: Color = Color(0xFF0B0B0E),
)

internal val LocalWhispBrand = staticCompositionLocalOf { WhispBrand() }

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
}

/** Animations off in developer options / accessibility (remove animations). */
@Composable
@ReadOnlyComposable
internal fun systemReduceMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    return Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
}

/**
 * The always-dark scope for camera, review, send sheet and viewer: whisp's ember
 * dark scheme whatever the wallpaper, so media sits on the same ink everywhere.
 */
@Composable
fun WhispDarkScope(content: @Composable () -> Unit) {
    MaterialExpressiveTheme(
        colorScheme = whispColorScheme(dark = true, contrast = LocalWhispContrast.current),
        motionScheme = MotionScheme.expressive(),
        typography = MaterialTheme.typography,
        content = content,
    )
}

@Composable
internal fun ProvideWhispLocals(reduceMotion: Boolean, contrast: WhispContrast, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalWhispBrand provides WhispBrand(),
        LocalReduceMotion provides reduceMotion,
        LocalWhispContrast provides contrast,
        content = content,
    )
}
