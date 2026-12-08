package whisp.chat.testing

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.core.ConversationEncryption
import whisp.chat.core.NotificationPreferences
import whisp.chat.core.OutboxStatus
import whisp.chat.core.RecipientStatus
import whisp.chat.ui.components.AvatarRing
import java.time.Instant

/** The screenshot data is the shared fixture, as iOS PreviewData is. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = android.app.Application::class)
class FixtureTest {
    @Test
    fun `reads the shared account, clock, roster and groups`() {
        assertEquals(Instant.parse("2026-12-05T12:00:00Z"), Fixture.now)
        assertEquals("Alex Rivera", Fixture.account.name)
        assertEquals("alexr", Fixture.account.discordUsername)
        assertEquals(listOf("Climbing crew", "Family"), Fixture.groups.map { it.name })
        assertEquals(listOf(5u, 3u), Fixture.groups.map { it.memberCount })
        assertEquals("u-me", Fixture.groupDetails.getValue("g-climb").createdById)
        assertEquals(ConversationEncryption.Downgraded(listOf("u-priya", "u-me")), Fixture.groupEncryption("g-climb"))
        assertEquals("Maya Chen", Fixture.inbox.first().senderName)
    }

    @Test
    fun `the roster covers every row state, and the outbox one active, one paused and one needs-update send`() {
        val rings = Fixture.friends.map { AvatarRing.of(it)::class.simpleName }.toSet()
        assertEquals(setOf("Unread", "Sending", "None", "Sent", "Failed", "NeedsUpdate", "Paused"), rings)
        assertEquals(11, Fixture.friends.size)
        val statuses = Fixture.outbox.map { it.status }
        assertEquals(1, statuses.count { it is OutboxStatus.Sending })
        assertEquals(1, statuses.count { it is OutboxStatus.Blocked })
        assertEquals(RecipientStatus.SKIPPED, Fixture.outbox.first { it.jobId == "j-4" }.recipients.last().status)
    }

    @Test
    fun `reads the shared cosmetics, camera and notification settings`() {
        val me = Fixture.cosmetics("u-me")
        assertEquals(0x5B3FD0u, me.accentColor)
        assertEquals("WHSP", me.guildTag?.tag)
        assertEquals(listOf("HypeSquad Balance", "Active Developer", "Early Supporter"), me.badges)
        assertEquals(0xC2410Cu, Fixture.cosmetics("u-maya").accentColor)
        assertEquals(listOf("golden hour at the crag" to 0.18f, "send it!!" to 0.62f), Fixture.cameraCaptions)
        assertEquals("g-climb", Fixture.cameraReplyTarget)
        assertEquals(NotificationPreferences(messages = true, friendActivity = true), Fixture.notificationPreferences)
    }
}
