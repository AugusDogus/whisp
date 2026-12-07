package whisp.chat.dev

import android.app.Application
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import whisp.chat.ui.components.SecureWindow
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class DemoModeTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val folder get() = requireNotNull(DemoMode.folder(context))

    @After
    fun clear() {
        folder.deleteRecursively()
    }

    @Test
    fun offWithoutDemoFiles() {
        File(folder, "notes.txt").writeText("not media")
        assertNull(DemoMode.camera(context))
        assertFalse(DemoMode.allowsScreenCapture(context))
    }

    @Test
    fun readsPhotosAndClipsByPrefixInNameOrder() {
        listOf("photo-2.png", "photo-1.jpg", "video-1.mp4", "cover.jpg", "video-2.mov").forEach { File(folder, it).writeBytes(byteArrayOf(0)) }
        val media = requireNotNull(DemoMedia.read(folder))
        assertEquals(listOf("photo-1.jpg", "photo-2.png"), media.photos.map(File::getName))
        assertEquals(listOf("video-1.mp4"), media.videos.map(File::getName))
        assertNotNull(DemoMode.camera(context))
        assertTrue(DemoMode.allowsScreenCapture(context))
    }

    @Test
    fun viewerStaysSecureWithoutDemoFiles() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { SecureWindow() }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
    }

    @Test
    fun demoFilesLetTheViewerBeRecorded() {
        File(folder, "photo-1.jpg").writeBytes(byteArrayOf(0))
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { SecureWindow() }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
    }
}
