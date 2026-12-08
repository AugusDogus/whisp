package whisp.chat.feature.friends

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.core.Friend
import whisp.chat.core.GroupSummary
import java.time.Instant

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = android.app.Application::class)
class WaitingNamesTest {
    private val resources = ApplicationProvider.getApplicationContext<android.app.Application>().resources
    private val now = Instant.parse("2026-12-05T12:00:00Z")

    private fun friend(id: String, name: String) = RailItem.FromFriend(Friend(id, name, null, 0u), 1, null, now)

    @Test
    fun `names who is waiting by first name, groups by name, and counts past three`() {
        val crew = RailItem.FromGroup(GroupSummary("g1", "Climbing crew", 5u, emptyList(), now, false, 2u), now)
        assertEquals("Maya and Climbing crew", waitingNames(resources, listOf(friend("a", "Maya Chen"), crew)))
        assertEquals(
            "Maya, Theo and Priya",
            waitingNames(resources, listOf(friend("a", "Maya Chen"), friend("b", "Theo Park"), friend("c", "Priya Natarajan"))),
        )
        assertEquals(
            "Maya, Theo and 2 others",
            waitingNames(resources, listOf(friend("a", "Maya Chen"), friend("b", "Theo Park"), friend("c", "Priya N"), crew)),
        )
    }
}
