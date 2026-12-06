package whisp.chat.ui.components

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/**
 * The one owner of the system bar icons in the signed-in graph: light icons while
 * [overMedia] (camera, review and viewer draw full-bleed over dark media), the
 * theme's otherwise. Screens never save and restore the appearance themselves:
 * with stacked entries a later restore would put back a stale value.
 */
@Composable
fun SystemBarIcons(overMedia: Boolean) {
    val window = LocalActivity.current?.window ?: return
    val view = LocalView.current
    val themeLight = !isSystemInDarkTheme()
    val light = themeLight && !overMedia
    SideEffect {
        val bars = WindowCompat.getInsetsController(window, view)
        bars.isAppearanceLightStatusBars = light
        bars.isAppearanceLightNavigationBars = light
    }
    DisposableEffect(window, view, themeLight) {
        onDispose {
            // Leaving the graph (sign-out): back to the theme's icons.
            val bars = WindowCompat.getInsetsController(window, view)
            bars.isAppearanceLightStatusBars = themeLight
            bars.isAppearanceLightNavigationBars = themeLight
        }
    }
}
