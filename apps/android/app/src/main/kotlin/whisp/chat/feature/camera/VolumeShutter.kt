package whisp.chat.feature.camera

import android.view.KeyEvent
import androidx.annotation.MainThread
import kotlinx.coroutines.flow.MutableSharedFlow

/**
 * The volume keys as a shutter while the viewfinder is on screen (Expo
 * `useVolumeKeyShutter`). The activity offers every key event; while nothing
 * listens they adjust the volume as usual.
 */
object VolumeShutter {
    private val presses = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private var listeners = 0

    /** True when [event] was taken as a shutter press (and must not change the volume). */
    @MainThread
    fun onKeyEvent(event: KeyEvent): Boolean {
        if (listeners == 0) return false
        if (event.keyCode != KeyEvent.KEYCODE_VOLUME_UP && event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        // One photo per press: fire on release, ignore key repeats.
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) presses.tryEmit(Unit)
        return true
    }

    /** Calls [onPress] for each volume key press until cancelled. */
    @MainThread
    suspend fun listen(onPress: () -> Unit) {
        listeners++
        try {
            presses.collect { onPress() }
        } finally {
            listeners--
        }
    }
}
