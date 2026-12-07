package whisp.chat.ui.components

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import whisp.chat.dev.DemoMode

/**
 * Marks the window secure while composed: no Recents thumbnail, screenshot or
 * screen recording of what it shows. For view-once media, whose plaintext must not
 * outlive the screen in a system snapshot.
 */
@Composable
fun SecureWindow() {
    val activity = LocalActivity.current ?: return
    // Debug demo mode only: lets a demo recording show the viewer. Release builds
    // compile a DemoMode that always says no.
    if (DemoMode.allowsScreenCapture(activity)) return
    val window = activity.window
    DisposableEffect(window) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}
