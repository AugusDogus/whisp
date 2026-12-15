package whisp.chat.feature.camera

import android.app.Application
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowCameraCharacteristics
import java.time.Duration

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class CameraAvailabilityTest {
    @Test
    fun `a released camera starts again before anything may use it`() {
        assertEquals(CameraAvailability.Starting, CameraAvailability.Ready.released())
        assertEquals(CameraAvailability.Starting, CameraAvailability.Failed.released())
        assertEquals(CameraAvailability.Starting, CameraAvailability.Starting.released())
    }

    @Test
    fun `a device without a camera still has none after release`() {
        assertEquals(CameraAvailability.None, CameraAvailability.None.released())
    }

    /**
     * A back camera Robolectric fakes but CameraX cannot open: the open settles on
     * [CameraAvailability.Failed], and a return after the linger starts over.
     */
    @Test
    fun `the last screen unbinding resets what the open settled on`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val characteristics = ShadowCameraCharacteristics.newCameraCharacteristics()
        shadowOf(characteristics).set(CameraCharacteristics.LENS_FACING, CameraCharacteristics.LENS_FACING_BACK)
        shadowOf(app.getSystemService(CameraManager::class.java)).addCamera("0", characteristics)
        val controller = CameraController(app)
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
        }
        val scope = CoroutineScope(Dispatchers.Main)
        scope.launch { controller.bind(owner, Lens.Back) }
        val deadline = System.currentTimeMillis() + 30_000
        while (controller.availability.value == CameraAvailability.Starting && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(10)
        }
        val settled = controller.availability.value
        assertEquals(CameraAvailability.Failed, settled)
        scope.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(CameraAvailability.Starting, controller.availability.value)
    }
}
