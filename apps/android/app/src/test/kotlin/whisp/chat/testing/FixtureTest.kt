package whisp.chat.testing

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.ui.components.AvatarRing

/** The screenshot data is the shared fixture, as iOS PreviewData is. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = android.app.Application::class)
class FixtureTest {
    @Test
    fun `the roster covers every ring state`() {
        val rings = Fixture.friends.map { AvatarRing.of(it)::class.simpleName }.toSet()
        assertEquals(setOf("Unread", "Sending", "None", "Sent", "Failed", "NeedsUpdate", "Paused"), rings)
    }
}
