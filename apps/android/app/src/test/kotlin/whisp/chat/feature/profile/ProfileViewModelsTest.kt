package whisp.chat.feature.profile

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import whisp.chat.core.CoreException
import whisp.chat.core.DeviceInfo
import whisp.chat.core.DiscordProfile
import whisp.chat.core.EncryptionResetPreview
import whisp.chat.core.NotificationPreferences
import whisp.chat.core.ProfileRefresh
import whisp.chat.core.RegisteredDevice
import whisp.chat.core.SafetyStatus
import whisp.chat.data.UiError
import whisp.chat.feature.groups.Load
import whisp.chat.testing.FakeCore
import whisp.chat.testing.MainDispatcherRule
import java.time.Instant

class ProfileViewModelsTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val core = FakeCore().apply { onSafetyStatus = { SafetyStatus.Allowed } }

    @Test
    fun `a stale profile refreshes once, quietly, if stale`() = runTest(main.dispatcher) {
        core.onDiscordProfile = { DiscordProfile("Augie", "augie", null, null, needsRefresh = true) }
        core.onRefreshDiscordProfile = { _, _ -> DiscordProfile("Augie B", "augie", null, null, needsRefresh = false) }
        val vm = ProfileViewModel(core, "me")
        advanceUntilIdle()

        assertEquals(listOf("refreshDiscordProfile:me:${ProfileRefresh.IF_STALE}"), core.calls.filter { it.startsWith("refresh") })
        assertEquals("Augie B", (vm.state.value.profile as Load.Loaded).value.name)
    }

    @Test
    fun `encryption reset previews, then resets only the previewed device`() = runTest(main.dispatcher) {
        core.onResetPreview = { EncryptionResetPreview("dev-1", 2u) }
        core.onResetEncryption = { DeviceInfo("dev-2") }
        val vm = EncryptionRecoveryViewModel(core)

        vm.start()
        advanceUntilIdle()
        assertEquals(EncryptionResetState.Confirm("dev-1", 2), vm.state.value)
        assertTrue(core.calls.none { it.startsWith("resetEncryption") })

        vm.confirm()
        advanceUntilIdle()

        assertEquals(listOf("resetEncryption:dev-1"), core.calls.filter { it.startsWith("resetEncryption") })
        assertEquals(EncryptionResetState.Done, vm.state.value)
    }

    @Test
    fun `revoking a device removes it from the list`() = runTest(main.dispatcher) {
        val now = Instant.parse("2026-12-05T12:00:00Z")
        core.onPrepareDevice = { DeviceInfo("dev-1") }
        core.onDevices = { listOf(RegisteredDevice("dev-1", "Pixel", now, true), RegisteredDevice("dev-0", "Old", now, false)) }
        core.onRevokeDevice = {}
        val vm = DevicesViewModel(core)
        advanceUntilIdle()

        val devices = (vm.state.value.devices as Load.Loaded).value
        vm.revoke(devices[0]) // this device: refused
        vm.revoke(devices[1])
        advanceUntilIdle()

        assertEquals(listOf("revokeDevice:dev-0"), core.calls.filter { it.startsWith("revoke") })
        assertEquals(listOf("dev-1"), (vm.state.value.devices as Load.Loaded).value.map { it.id })
    }

    @Test
    fun `a failed notification toggle reverts`() = runTest(main.dispatcher) {
        core.onNotificationPreferences = { NotificationPreferences(messages = true, friendActivity = true) }
        core.onSetNotificationPreferences = { throw CoreException.Network("offline") }
        val vm = NotificationSettingsViewModel(core)
        advanceUntilIdle()

        vm.setFriendActivity(false)
        advanceUntilIdle()

        assertEquals(NotificationPreferences(true, true), (vm.state.value.preferences as Load.Loaded).value)
        assertEquals(UiError.Offline, vm.state.value.error)
    }

    @Test
    fun `a notification toggle made during a save is saved next`() = runTest(main.dispatcher) {
        val first = CompletableDeferred<Unit>()
        val sent = mutableListOf<NotificationPreferences>()
        core.onNotificationPreferences = { NotificationPreferences(messages = true, friendActivity = true) }
        core.onSetNotificationPreferences = {
            sent += it
            first.await()
        }
        val vm = NotificationSettingsViewModel(core)
        advanceUntilIdle()

        vm.setMessages(false)
        advanceUntilIdle()
        vm.setFriendActivity(false)
        assertEquals(Load.Loaded(NotificationPreferences(false, false)), vm.state.value.preferences)
        first.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(NotificationPreferences(false, true), NotificationPreferences(false, false)), sent)
        assertEquals(NotificationsUiState(Load.Loaded(NotificationPreferences(false, false))), vm.state.value)
    }

    @Test
    fun `a toggle that fails after another was saved reverts only itself`() = runTest(main.dispatcher) {
        val first = CompletableDeferred<Unit>()
        core.onNotificationPreferences = { NotificationPreferences(messages = true, friendActivity = true) }
        core.onSetNotificationPreferences = {
            first.await()
            if (!it.friendActivity) throw CoreException.Network("offline")
        }
        val vm = NotificationSettingsViewModel(core)
        advanceUntilIdle()

        vm.setMessages(false)
        advanceUntilIdle()
        vm.setFriendActivity(false)
        first.complete(Unit)
        advanceUntilIdle()

        assertEquals(
            NotificationsUiState(Load.Loaded(NotificationPreferences(messages = false, friendActivity = true)), error = UiError.Offline),
            vm.state.value,
        )
    }

    @Test
    fun `deleting the account releases push first and reports a server failure`() = runTest(main.dispatcher) {
        val order = mutableListOf<String>()
        core.onDeleteAccount = { order += "delete"; throw CoreException.Network("offline") }
        val vm = AccountViewModel(core, beforeDelete = { order += "unregister" })

        vm.deleteAccount()
        advanceUntilIdle()

        assertEquals(listOf("unregister", "delete"), order)
        assertEquals(DeleteState.Failed(UiError.Offline), vm.delete.value)
    }

    @Test
    fun `unblocking happens at once, and Undo blocks them again`() = runTest(main.dispatcher) {
        val user = whisp.chat.core.BlockedUser("u-spam", "Spam", null)
        core.onBlockedUsers = { listOf(user) }
        core.onUnblockUser = {}
        core.onBlockUser = {}
        val vm = BlockedAccountsViewModel(core)
        advanceUntilIdle()

        vm.unblock(user)
        advanceUntilIdle()
        assertEquals(emptyList<whisp.chat.core.BlockedUser>(), (vm.state.value.users as Load.Loaded).value)

        vm.undoUnblock(user)
        advanceUntilIdle()
        assertEquals(listOf("unblockUser:u-spam", "blockUser:u-spam"), core.calls.filter { it.contains("lockUser") })
        assertEquals(listOf(user), (vm.state.value.users as Load.Loaded).value)
    }

    @Test
    fun `pull to refresh reloads blocked accounts with the spinner`() = runTest(main.dispatcher) {
        var loads = 0
        core.onBlockedUsers = { loads++; emptyList() }
        val vm = BlockedAccountsViewModel(core)
        advanceUntilIdle()
        vm.refresh()
        assertTrue(vm.state.value.refreshing)
        advanceUntilIdle()
        assertEquals(2, loads)
        assertEquals(false, vm.state.value.refreshing)
    }

    @Test
    fun `a device that changed while confirming resets nothing and says so`() = runTest(main.dispatcher) {
        core.onResetPreview = { EncryptionResetPreview("dev-1", 0u) }
        core.onResetEncryption = { throw CoreException.AccountChanged("encryption reset") }
        val vm = EncryptionRecoveryViewModel(core)
        vm.start()
        advanceUntilIdle()
        vm.confirm()
        advanceUntilIdle()
        assertEquals(EncryptionResetState.Changed, vm.state.value)
    }
}
