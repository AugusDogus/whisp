package whisp.chat.feature.camera

import android.Manifest
import android.app.Application
import androidx.camera.core.Preview
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import whisp.chat.core.Account
import whisp.chat.core.Friend
import whisp.chat.core.MediaKind
import whisp.chat.core.SafetyStatus
import whisp.chat.testing.FakeCore
import whisp.chat.ui.theme.WhispTheme
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class CameraPreviewTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `a cancelled navigation restores the previous preview and a late disposal leaves the new one alone`() {
        val controller = CameraController(ApplicationProvider.getApplicationContext())
        val first = Preview.SurfaceProvider {}
        val second = Preview.SurfaceProvider {}
        controller.attachViewfinder(first)
        controller.attachViewfinder(second)
        controller.detachViewfinder(second)
        assertSame(first, controller.preview.surfaceProvider)
        controller.attachViewfinder(second)
        controller.detachViewfinder(first)
        assertSame(second, controller.preview.surfaceProvider)
        controller.detachViewfinder(second)
        assertNull(controller.preview.surfaceProvider)
    }

    @Test
    fun `discard and send each give CameraX a fresh preview provider`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        val controller = CameraController(app)
        val core = FakeCore().apply {
            onFriends = { listOf(Friend("a", "Avery", null, 1u)) }
            onGroups = { emptyList() }
            onSafetyStatus = { SafetyStatus.Allowed }
            onEnqueueSend = { "job" }
        }
        val model = CameraViewModel(
            core, CaptureStore(File(app.cacheDir, "captures")), sends = { _, _ -> },
            captionBurner = { _, _, _, output, _ -> output.writeText("photo") },
        )
        compose.setContent {
            WhispTheme(dynamicColor = false, reduceMotion = true) {
                CompositionLocalProvider(LocalCameraController provides controller) {
                    CameraRoute(model, Account("me", "Me", null, "me"), emptyFlow(), onOpenFriends = {})
                }
            }
        }

        // CameraX accepts a surface only once per request. Each new PreviewView
        // must register its own provider, even though the lens never changed.
        var previous = compose.runOnIdle { controller.preview.surfaceProvider }
        assertNotNull(previous)
        for (send in listOf(false, true)) {
            compose.runOnIdle {
                val photo = model.newCaptureFile(MediaKind.PHOTO).apply { writeText("photo") }
                model.onCaptured(photo, MediaKind.PHOTO)
            }
            compose.runOnIdle {
                assertNull(controller.preview.surfaceProvider)
                if (send) {
                    model.toggle("a")
                    model.send()
                } else {
                    model.discard()
                }
            }
            val current = compose.runOnIdle { controller.preview.surfaceProvider }
            assertNotNull(current)
            assertNotSame(previous, current)
            previous = current
        }
    }
}
