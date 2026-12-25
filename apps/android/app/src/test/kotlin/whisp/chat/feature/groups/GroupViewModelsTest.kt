package whisp.chat.feature.groups

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import whisp.chat.core.ConversationEncryption
import whisp.chat.core.ConversationTarget
import whisp.chat.core.Friend
import whisp.chat.core.GroupDetails
import whisp.chat.core.GroupMember
import whisp.chat.core.InboxItem
import whisp.chat.core.MediaKind
import whisp.chat.testing.FakeCore
import whisp.chat.testing.MainDispatcherRule
import java.time.Instant

class GroupViewModelsTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val now = Instant.parse("2026-12-05T12:00:00Z")
    private val details = GroupDetails(
        "g1", "climbers", "me",
        listOf(GroupMember("me", "Augie", null, null), GroupMember("u1", "Avery", null, null), GroupMember("u2", "Bea", null, null)),
    )
    private val core = FakeCore().apply {
        onGroup = { details }
        onGroups = { emptyList() }
        onFriends = { listOf(Friend("u1", "Avery", null, 0u), Friend("u3", "Cal", null, 0u), Friend("u4", "Dee", null, 0u)) }
    }

    private fun item(id: String, sender: String, minutesAgo: Long) =
        InboxItem(id, "m$id", sender, null, now.minusSeconds(minutesAgo * 60), MediaKind.PHOTO, "g1")

    @Test
    fun `group whisps are grouped by sender, oldest first`() = runTest(main.dispatcher) {
        core.onGroupInbox = { listOf(item("a2", "u1", 1), item("b1", "u2", 5), item("a1", "u1", 10)) }
        val vm = GroupViewModel(core, "g1")
        advanceUntilIdle()

        val senders = vm.state.value.bySender
        assertEquals(listOf("u1", "u2"), senders.map { it.senderId })
        assertEquals(listOf("a1", "a2"), senders.first().items.map { it.deliveryId })
        assertEquals("Avery", senders.first().name)
    }

    @Test
    fun `the sender with the newest whisp comes first`() = runTest(main.dispatcher) {
        // Avery's only whisp is older than Bea's: Bea first, as on iOS and the Friends rail.
        core.onGroupInbox = { listOf(item("a1", "u1", 50), item("b1", "u2", 15), item("b0", "u2", 40)) }
        val vm = GroupViewModel(core, "g1")
        advanceUntilIdle()

        val senders = vm.state.value.bySender
        assertEquals(listOf("u2", "u1"), senders.map { it.senderId })
        assertEquals(listOf("b0", "b1"), senders.first().items.map { it.deliveryId })
    }

    @Test
    fun `the member strip is you, then everyone by name`() {
        val members = listOf(
            GroupMember("u-maya", "Maya Chen", null, null),
            GroupMember("me", "Alex Rivera", null, null),
            GroupMember("u-theo", "Theo Park", null, null),
            GroupMember("u-jordan", "jordan Lee", null, null),
        )
        assertEquals(listOf("me", "u-jordan", "u-maya", "u-theo"), memberStrip(members, myId = "me").map { it.id })
    }

    @Test
    fun `group whisps follow the core's group inbox without reloading`() = runTest(main.dispatcher) {
        var loads = 0
        core.onGroupInbox = {
            loads += 1
            listOf(item("a1", "u1", 10), item("b1", "u2", 5))
        }
        val vm = GroupViewModel(core, "g1")
        advanceUntilIdle()
        assertEquals(1, loads)

        // The viewer acknowledged a1 (or a push refreshed the inbox): the core publishes.
        core.groupInboxListeners.getValue("g1").forEach { it.onGroupInboxChanged(listOf(item("b1", "u2", 5))) }
        advanceUntilIdle()

        assertEquals(listOf("b1"), vm.state.value.unread.map { it.deliveryId })
        assertEquals(1, loads)
    }

    @Test
    fun `a whisp viewed while a refresh waits for details stays viewed`() = runTest(main.dispatcher) {
        val slow = CompletableDeferred<GroupDetails>()
        core.onGroup = { slow.await() }
        core.onGroupInbox = { listOf(item("a1", "u1", 10)) }
        val vm = GroupViewModel(core, "g1")
        advanceUntilIdle()
        assertEquals(listOf("a1"), vm.state.value.unread.map { it.deliveryId })

        // The viewer acknowledged a1.
        core.groupInboxListeners.getValue("g1").forEach { it.onGroupInboxChanged(emptyList()) }
        advanceUntilIdle()
        slow.complete(details)
        advanceUntilIdle()

        assertEquals(emptyList<InboxItem>(), vm.state.value.unread)
        assertFalse(vm.state.value.refreshing)
        assertEquals(Load.Loaded(details), vm.state.value.details)
    }

    @Test
    fun `reloading details on return leaves the group inbox to the subscription`() = runTest(main.dispatcher) {
        var loads = 0
        core.onGroupInbox = {
            loads += 1
            emptyList()
        }
        val vm = GroupViewModel(core, "g1")
        advanceUntilIdle()
        core.onGroup = { details.copy(name = "boulderers") }

        vm.reloadDetails()
        advanceUntilIdle()

        assertEquals("boulderers", (vm.state.value.details as Load.Loaded).value.name)
        assertEquals(1, loads)
    }

    @Test
    fun `group settings show how the conversation is protected`() = runTest(main.dispatcher) {
        core.onConversationEncryption = { target ->
            assertEquals(ConversationTarget.Group("g1"), target)
            ConversationEncryption.Downgraded(listOf("u2"))
        }
        val vm = GroupSettingsViewModel(core, "g1")
        advanceUntilIdle()

        assertEquals(ConversationEncryption.Downgraded(listOf("u2")), vm.state.value.encryption)
    }

    @Test
    fun `renaming trims the name and needs a change`() = runTest(main.dispatcher) {
        core.onRenameGroup = { _, _ -> }
        val vm = GroupSettingsViewModel(core, "g1")
        advanceUntilIdle()
        assertFalse(vm.state.value.canRename)

        vm.setName("  boulderers ")
        vm.rename()
        advanceUntilIdle()

        assertTrue("renameGroup:g1:boulderers" in core.calls)
        assertEquals(GroupSettingsMessage.Renamed, vm.messages.first())
    }

    @Test
    fun `adding members only offers friends not already in the group`() = runTest(main.dispatcher) {
        core.onAddGroupMembers = { _, _ -> }
        val vm = MemberPickerViewModel(core, MemberPickerMode.AddTo("g1"))
        advanceUntilIdle()

        assertEquals(listOf("u3", "u4"), vm.state.value.candidates.map { it.id })
        vm.toggle("u4")
        vm.submit()
        advanceUntilIdle()

        assertTrue("addGroupMembers:g1:u4" in core.calls)
        assertEquals(MemberPickerResult.Added(1), vm.results.first())
    }

    @Test
    fun `creating a group needs a valid name and a member`() = runTest(main.dispatcher) {
        core.onCreateGroup = { _, _ -> "g9" }
        val vm = MemberPickerViewModel(core, MemberPickerMode.Create)
        advanceUntilIdle()

        vm.toggle("u1")
        vm.setName("   ")
        assertFalse(vm.canSubmit)
        vm.setName(" crew ")
        vm.submit()
        advanceUntilIdle()

        assertTrue("createGroup:crew:u1" in core.calls)
        assertEquals(MemberPickerResult.Created("g9", "crew"), vm.results.first())
    }

    @Test
    fun `creating a group picks friends first, then names them`() = runTest(main.dispatcher) {
        val vm = MemberPickerViewModel(core, MemberPickerMode.Create)
        advanceUntilIdle()
        assertEquals(PickerStep.Pick, vm.state.value.step)

        vm.next()
        assertEquals(PickerStep.Pick, vm.state.value.step)
        vm.toggle("u1")
        vm.next()
        assertEquals(PickerStep.Name, vm.state.value.step)

        assertTrue(vm.back())
        assertEquals(PickerStep.Pick, vm.state.value.step)
        assertEquals(listOf("u1"), vm.state.value.selected)
        assertFalse(vm.back())
    }

    @Test
    fun `adding members knows the group's name for when everyone is already in it`() = runTest(main.dispatcher) {
        val vm = MemberPickerViewModel(core, MemberPickerMode.AddTo("g1"))
        advanceUntilIdle()
        assertEquals("climbers", vm.state.value.groupName)
    }
}
