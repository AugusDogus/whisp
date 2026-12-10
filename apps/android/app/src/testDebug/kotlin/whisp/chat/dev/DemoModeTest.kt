package whisp.chat.dev

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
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
    }

    @Test
    fun readsPhotosAndClipsByPrefixInNameOrder() {
        listOf("photo-2.png", "photo-1.jpg", "video-1.mp4", "cover.jpg", "video-2.mov").forEach { File(folder, it).writeBytes(byteArrayOf(0)) }
        val media = requireNotNull(DemoMedia.read(folder))
        assertEquals(listOf("photo-1.jpg", "photo-2.png"), media.photos.map(File::getName))
        assertEquals(listOf("video-1.mp4"), media.videos.map(File::getName))
        assertNotNull(DemoMode.camera(context))
    }
}
