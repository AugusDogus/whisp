package whisp.chat.dev

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class DemoViewfinderTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val folder get() = requireNotNull(DemoMode.folder(context))
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @After
    fun clear() {
        scope.cancel()
        folder.deleteRecursively()
    }

    @Test
    fun recordingKeepsTheSceneUntilTheClipHasAFrame() {
        // Seen on the emulator: the viewfinder went black for seconds while the clip's player started.
        File(folder, "photo-1.jpg").writeBytes(byteArrayOf(0))
        File(folder, "video-1.mp4").writeBytes(byteArrayOf(0))
        val camera = requireNotNull(DemoMode.camera(context))
        compose.setContent { camera.Viewfinder(Modifier.fillMaxSize()) }
        compose.onNodeWithTag(DEMO_SCENE_TAG, useUnmergedTree = true).assertExists()

        val take = File(context.cacheDir, "take.mp4")
        scope.launch { camera.record(take, maxDurationMs = 60_000) }
        compose.waitUntil(5_000) { take.exists() }
        compose.waitForIdle()

        // The clip has rendered nothing yet (Robolectric decodes no video): the scene stays.
        compose.onNodeWithTag(DEMO_SCENE_TAG, useUnmergedTree = true).assertExists()
        camera.stopRecording()
    }
}
