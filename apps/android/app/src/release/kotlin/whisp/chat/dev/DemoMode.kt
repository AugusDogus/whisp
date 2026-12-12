package whisp.chat.dev

import android.content.Context
import whisp.chat.feature.camera.DemoCamera

/**
 * Release builds have no demo mode: the camera is always the camera. The debug
 * source set has the real one.
 */
object DemoMode {
    @Suppress("UNUSED_PARAMETER")
    fun camera(context: Context): DemoCamera? = null
}
