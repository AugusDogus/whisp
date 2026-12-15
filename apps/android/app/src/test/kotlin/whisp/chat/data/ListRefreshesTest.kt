package whisp.chat.data

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.core.Account
import whisp.chat.core.CoreException
import whisp.chat.core.DeviceInfo
import whisp.chat.core.SessionState
import whisp.chat.feature.friends.FriendsViewModel
import whisp.chat.testing.FakeCore
import whisp.chat.testing.MainDispatcherRule
import whisp.chat.testing.TelemetryRule

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ListRefreshesTest {
    @get:Rule
    val main = MainDispatcherRule()

    @get:Rule
    val telemetry = TelemetryRule()

    private val core = FakeCore().apply { session = SessionState.SignedIn(Account("me", "Augie", null, null)) }

    private fun count(name: String) = core.calls.count { it == name }

    @Test
    fun `a cold launch refreshes each list once for the bootstrapper and the Friends page`() = runTest(main.dispatcher) {
        // Requests take a while, as on a phone, so both callers ask while they run.
        val network = CompletableDeferred<Unit>()
        core.onPrepareDevice = { DeviceInfo("dev") }
        core.onReshareSentKeys = { 0u }
        core.onOutbox = { core.calls += "outbox"; network.await(); emptyList() }
        core.onRefreshInbox = { core.calls += "refreshInbox"; network.await(); emptyList() }
        core.onFriendRequests = { core.calls += "friendRequests"; network.await(); emptyList() }
        core.onGroups = { core.calls += "groups"; network.await(); emptyList() }
        val refreshes = ListRefreshes(core)
        val bootstrapper = SessionBootstrapper(core, { _, _ -> }, backgroundScope, refreshes = refreshes)

        // Both start in the same frame at launch: the foreground and the warm Friends page.
        bootstrapper.onForeground()
        val friends = FriendsViewModel(core, refreshes) { _, _ -> }
        // The purge runs on Dispatchers.IO, outside the virtual test scheduler.
        bootstrapper.startup.first { it !is StartupState.Starting }
        runCurrent()
        network.complete(Unit)
        // The owner can be in backgroundScope, which advanceUntilIdle skips.
        runCurrent()

        assertEquals(StartupState.Ready, bootstrapper.startup.value)
        assertEquals(false, friends.state.value.loading)
        assertEquals(1, count("refreshInbox"))
        assertEquals(1, count("groups"))
        assertEquals(1, count("friendRequests"))
        assertEquals(1, count("outbox"))

        // Pull to refresh later is a new request.
        friends.pullToRefresh()
        advanceUntilIdle()
        assertEquals(2, count("refreshInbox"))
    }

    @Test
    fun `an inline waiter can immediately start a fresh request`() = runTest {
        val flight = SingleFlight<Int>()
        val gate = CompletableDeferred<Unit>()
        val owner = async { flight.run("me") { gate.await(); 1 } }
        runCurrent()
        val waiter = async(Dispatchers.Unconfined) {
            assertEquals(1, flight.run("me") { error("should join") })
            flight.run("me") { 2 }
        }
        gate.complete(Unit)
        assertEquals(1, owner.await())
        assertEquals(2, waiter.await())
    }

    @Test
    fun `a shared refresh failure reaches every caller`() = runTest(main.dispatcher) {
        val gate = CompletableDeferred<Unit>()
        core.onRefreshInbox = {
            core.calls += "refreshInbox"
            gate.await()
            throw CoreException.Network("offline")
        }
        val refreshes = ListRefreshes(core)
        val first = async { runCatching { refreshes.refreshInbox() } }
        val second = async { runCatching { refreshes.refreshInbox() } }
        runCurrent()
        gate.complete(Unit)

        assertTrue(first.await().exceptionOrNull() is CoreException.Network)
        assertTrue(second.await().exceptionOrNull() is CoreException.Network)
        assertEquals(1, count("refreshInbox"))
    }

    @Test
    fun `cancelling the caller running a refresh cancels it and a waiter runs its own`() = runTest(main.dispatcher) {
        val gate = CompletableDeferred<Unit>()
        var cancelled = 0
        core.onGroups = {
            core.calls += "groups"
            try {
                gate.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancelled += 1
                throw e
            }
            emptyList()
        }
        val refreshes = ListRefreshes(core)
        val owner = launch { refreshes.groups() }
        val waiter = async { refreshes.groups() }
        runCurrent()
        owner.cancel()
        runCurrent()
        gate.complete(Unit)

        assertEquals(emptyList<Any>(), waiter.await())
        assertEquals(1, cancelled)
        assertEquals(2, count("groups"))
    }

    @Test
    fun `a refresh for another account is never joined`() = runTest(main.dispatcher) {
        val gate = CompletableDeferred<Unit>()
        core.onFriendRequests = {
            core.calls += "friendRequests"
            gate.await()
            emptyList()
        }
        val refreshes = ListRefreshes(core)
        val previous = async { refreshes.friendRequests() }
        runCurrent()
        core.session = SessionState.SignedIn(Account("other", "Bea", null, null))
        val next = async { refreshes.friendRequests() }
        runCurrent()
        gate.complete(Unit)
        previous.await()
        next.await()

        assertEquals(2, count("friendRequests"))
    }
}
