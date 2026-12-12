package whisp.chat.feature.camera

import android.app.Application
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class VolumeShutterTest {
    private fun key(action: Int, code: Int = KeyEvent.KEYCODE_VOLUME_DOWN) = KeyEvent(action, code)

    @Test
    fun `volume keys change the volume while no viewfinder listens`() {
        assertFalse(VolumeShutter.onKeyEvent(key(KeyEvent.ACTION_DOWN)))
        assertFalse(VolumeShutter.onKeyEvent(key(KeyEvent.ACTION_UP)))
    }

    @Test
    fun `each press takes one photo while the viewfinder listens`() = runTest(UnconfinedTestDispatcher()) {
        var photos = 0
        val listening = launch { VolumeShutter.listen { photos++ } }

        assertTrue(VolumeShutter.onKeyEvent(key(KeyEvent.ACTION_DOWN)))
        assertTrue(VolumeShutter.onKeyEvent(key(KeyEvent.ACTION_DOWN))) // key repeat
        assertTrue(VolumeShutter.onKeyEvent(key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP)))
        assertFalse("other keys pass through", VolumeShutter.onKeyEvent(key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
        assertEquals(1, photos)

        listening.cancel()
        assertFalse(VolumeShutter.onKeyEvent(key(KeyEvent.ACTION_UP)))
    }
}
