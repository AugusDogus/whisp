package whisp.chat.ui.components

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = android.app.Application::class)
class RelativeTimeTest {
    private val resources = ApplicationProvider.getApplicationContext<android.app.Application>().resources
    private val now = Instant.parse("2026-12-05T12:00:00Z")

    private fun ago(seconds: Long) = RelativeTime.short(resources, now.minusSeconds(seconds), now, ZoneOffset.UTC)

    @Test
    fun `reads the same compact times as iOS`() {
        assertEquals("Just now", ago(30))
        assertEquals("2m ago", ago(120))
        assertEquals("3h ago", ago(3 * 3_600))
        assertEquals("4d ago", ago(4 * 86_400))
        assertEquals("2w ago", ago(14 * 86_400))
        assertEquals("Oct 1", ago(65 * 86_400))
        assertEquals("Just now", RelativeTime.short(resources, now.plusSeconds(60), now, ZoneOffset.UTC))
    }
}
