package whisp.chat.feature.friends

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import whisp.chat.core.ConversationEncryption
import whisp.chat.core.DiscordProfile
import whisp.chat.core.Friend
import whisp.chat.core.InboxItem
import whisp.chat.core.MediaKind
import whisp.chat.feature.groups.Load
import whisp.chat.testing.FakeCore
import whisp.chat.testing.MainDispatcherRule
import java.time.Instant

class FriendProfileViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val now = Instant.parse("2026-12-05T12:00:00Z")
    private val core = FakeCore().apply {
        onDiscordProfile = { DiscordProfile("Maya Chen", "maya", null, null, needsRefresh = false) }
        onConversationEncryption = { ConversationEncryption.PostQuantum }
        onRemoveFriend = {}
    }

    @Test
    fun `loads their Discord profile, follows their row and counts only their direct unread whisps`() = runTest(main.dispatcher) {
        val vm = FriendProfileViewModel(core, "u-maya")
        advanceUntilIdle()
        core.publishFriends(listOf(Friend("u-maya", "Maya Chen", null, 12u, unreadCount = 2u)))
        core.publishInbox(
            listOf(
                InboxItem("d1", "m1", "u-maya", "Maya Chen", now, MediaKind.PHOTO),
                InboxItem("d2", "m2", "u-maya", "Maya Chen", now.minusSeconds(60), MediaKind.PHOTO),
                InboxItem("d3", "m3", "u-maya", "Maya Chen", now, MediaKind.PHOTO, "g1"),
                InboxItem("d4", "m4", "u-theo", "Theo Park", now, MediaKind.PHOTO),
            ),
        )
        advanceUntilIdle()

        val state = vm.state.value
        assertEquals("Maya Chen", (state.profile as Load.Loaded).value.name)
        assertEquals(12u, state.friend?.streak)
        assertEquals(listOf("d2", "d1"), state.unread.map { it.deliveryId })
        assertEquals(ConversationEncryption.PostQuantum, state.encryption)
    }

    @Test
    fun `removing them asks the core and reports it once`() = runTest(main.dispatcher) {
        val vm = FriendProfileViewModel(core, "u-maya")
        advanceUntilIdle()
        vm.remove()
        advanceUntilIdle()
        assertEquals(listOf("removeFriend:u-maya"), core.calls.filter { it.startsWith("removeFriend") })
        assertEquals(FriendProfileMessage.Removed, vm.messages.first())
    }
}
