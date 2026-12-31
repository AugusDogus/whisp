package whisp.chat.feature.camera

import android.app.Application
import android.hardware.camera2.CaptureRequest
import androidx.camera.core.ImageCapture
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class PhotoFlashTest {
    @Before
    fun pixel() {
        ShadowBuild.setManufacturer("Google")
        ShadowBuild.setModel("Pixel 8 Pro")
    }

    @Test
    fun `the rear video snapshot keeps torch exposure without forcing the light on`() {
        val capture = photoCapture(Lens.Back, withVideo = true)
        for (mode in FlashMode.entries) {
            capture.flashMode = mode.cameraX
            assertEquals(mode.cameraX, capture.flashMode)
            assertEquals(CaptureRequest.CONTROL_AE_MODE_ON, capture.option(CaptureRequest.CONTROL_AE_MODE))
            assertNull(capture.option(CaptureRequest.FLASH_MODE))
        }
    }

    @Test
    fun `selfies and photo only sessions keep CameraX exposure control`() {
        for (lens in Lens.entries) {
            assertNull(photoCapture(lens, withVideo = false).option(CaptureRequest.CONTROL_AE_MODE))
        }
        assertNull(photoCapture(Lens.Front, withVideo = true).option(CaptureRequest.CONTROL_AE_MODE))
    }

    @Test
    fun `other Android devices also keep torch exposure on rear video snapshots`() {
        for ((manufacturer, model) in listOf("samsung" to "SM-S921U1", "TCL" to "9465G")) {
            ShadowBuild.setManufacturer(manufacturer)
            ShadowBuild.setModel(model)
            val capture = photoCapture(Lens.Back, withVideo = true)
            assertEquals(CaptureRequest.CONTROL_AE_MODE_ON, capture.option(CaptureRequest.CONTROL_AE_MODE))
            assertNull(capture.option(CaptureRequest.FLASH_MODE))
        }
    }

    private fun ImageCapture.option(key: CaptureRequest.Key<Int>): Any? {
        val config = currentConfig
        val option = config.listOptions().singleOrNull { it.token == key } ?: return null
        return config.retrieveOption(option)
    }
}
