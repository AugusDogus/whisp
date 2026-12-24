package whisp.chat.dev

import android.content.Context
import whisp.chat.feature.camera.DemoCamera

/**
 * Release builds have no demo mode: the camera is always the camera. The debug
 * source set has the real one.
 */
object DemoMode {
    const val previewReceipts = false

    @Suppress("UNUSED_PARAMETER")
    internal fun receiptCore(context: Context, scope: kotlinx.coroutines.CoroutineScope): whisp.chat.core.WhispCoreInterface? = null

    @Suppress("UNUSED_PARAMETER")
    fun camera(context: Context): DemoCamera? = null
}
