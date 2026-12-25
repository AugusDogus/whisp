package whisp.chat.data

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.core.CoreException
import whisp.chat.core.NoHandle
import whisp.chat.core.Subscription
import whisp.chat.testing.FakeCore
import whisp.chat.testing.TelemetryRule

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class SessionBootstrapperTest {
    private val core = FakeCore()

    @get:Rule
    val telemetry = TelemetryRule()

    @Test
    fun `a failed plaintext purge does not stop startup`() = runTest {
        core.onPurgePlaintext = { throw CoreException.Storage("plaintext removal", "permission denied") }
        val bootstrapper = SessionBootstrapper(core, { _, _ -> }, backgroundScope)

        bootstrapper.onForeground()
        val startup = bootstrapper.startup.first { it !is StartupState.Starting }

        assertTrue("restoreSession" in core.calls)
        assertEquals(StartupState.Ready, startup)
        assertEquals(listOf("purge plaintext"), telemetry.actions)
    }

    @Test
    fun `failed foreground steps are recorded by step`() = runTest {
        core.session = whisp.chat.core.SessionState.SignedIn(whisp.chat.core.Account("me", "Augie", null, null))
        core.onPrepareDevice = { throw CoreException.Storage("device manifest", "disk full") }
        core.onReshareSentKeys = { 0u }
        core.onOutbox = { emptyList() }
        core.onRefreshInbox = { throw CoreException.Network("offline") }
        core.onFriendRequests = { emptyList() }
        core.onGroups = { emptyList() }
        val bootstrapper = SessionBootstrapper(core, { _, _ -> }, backgroundScope)

        bootstrapper.onForeground()
        bootstrapper.startup.first { it is StartupState.Ready }
        kotlinx.coroutines.yield()

        assertEquals(listOf("prepare device", "refresh inbox"), telemetry.actions)
    }

    @Test
    fun `a signed-in foreground refreshes requests and groups and registers push`() = runTest {
        var registered = 0
        core.session = whisp.chat.core.SessionState.SignedIn(whisp.chat.core.Account("me", "Augie", null, null))
        core.onPrepareDevice = { core.calls += "prepareDevice"; whisp.chat.core.DeviceInfo("dev") }
        core.onReshareSentKeys = { core.calls += "reshareSentKeys"; 0u }
        core.onOutbox = { core.calls += "outbox"; emptyList() }
        core.onRefreshInbox = { emptyList() }
        core.onFriendRequests = { core.calls += "friendRequests"; emptyList() }
        core.onGroups = { core.calls += "groups"; emptyList() }
        val bootstrapper = SessionBootstrapper(core, { _, _ -> }, backgroundScope, registerPush = { registered += 1 })

        bootstrapper.onForeground()
        bootstrapper.startup.first { it is StartupState.Ready }
        kotlinx.coroutines.yield()

        assertTrue("outbox" in core.calls)
        assertTrue(core.calls.indexOf("outbox") < core.calls.indexOf("prepareDevice"))
        assertTrue(core.calls.indexOf("prepareDevice") < core.calls.indexOf("reshareSentKeys"))
        assertTrue("friendRequests" in core.calls)
        assertTrue("groups" in core.calls)
        assertTrue(registered >= 1)
    }

    @Test
    fun `live updates run from foreground to background and resume on the next foreground`() = runTest {
        var started = 0
        var cancelled = 0
        core.onStartLiveUpdates = {
            started += 1
            object : Subscription(NoHandle) {
                override fun close() {
                    cancelled += 1
                }
            }
        }
        val bootstrapper = SessionBootstrapper(core, { _, _ -> }, backgroundScope)

        bootstrapper.onForeground()
        bootstrapper.onForeground()
        testScheduler.runCurrent()
        assertEquals(1, started)
        assertEquals(0, cancelled)

        bootstrapper.onBackground()
        testScheduler.runCurrent()
        assertEquals(1, cancelled)

        bootstrapper.onForeground()
        testScheduler.runCurrent()
        assertEquals(2, started)
        assertEquals(1, cancelled)
    }
}
