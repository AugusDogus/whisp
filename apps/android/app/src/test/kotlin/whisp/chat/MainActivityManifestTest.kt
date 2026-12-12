package whisp.chat

import android.app.Application
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class MainActivityManifestTest {
    /** Switching light and dark must not recreate the activity (a black frame between themes). */
    @Test
    fun handlesUiModeChangesInPlace() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val info = context.packageManager.getActivityInfo(ComponentName(context, MainActivity::class.java), PackageManager.GET_META_DATA)
        assertTrue("MainActivity must declare configChanges=\"uiMode\"", info.configChanges and ActivityInfo.CONFIG_UI_MODE != 0)
    }
}
