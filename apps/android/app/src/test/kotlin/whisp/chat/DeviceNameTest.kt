package whisp.chat

import android.app.Application
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class DeviceNameTest {
    @Test
    fun `the registered device name is the hardware model, never the name the user gave the phone`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        Settings.Global.putString(context.contentResolver, Settings.Global.DEVICE_NAME, "Ana's Pixel")
        ShadowBuild.setManufacturer("Google")
        ShadowBuild.setModel("Pixel 9")

        assertEquals("Google Pixel 9", deviceName())
    }

    @Test
    fun `a device without model information gets a generic name`() {
        ShadowBuild.setManufacturer("")
        ShadowBuild.setModel(" ")

        assertEquals("Android device", deviceName())
    }
}
