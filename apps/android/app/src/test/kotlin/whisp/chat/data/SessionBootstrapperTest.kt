package whisp.chat.data

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.core.CoreException
import whisp.chat.testing.FakeCore

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class SessionBootstrapperTest {
    private val core = FakeCore()

    @Test
    fun `a failed plaintext purge does not stop startup`() = runTest {
        core.onPurgePlaintext = { throw CoreException.Storage("plaintext removal", "permission denied") }
        val bootstrapper = SessionBootstrapper(core, { _, _ -> }, backgroundScope)

        bootstrapper.onForeground()
        val startup = bootstrapper.startup.first { it !is StartupState.Starting }

        assertTrue("restoreSession" in core.calls)
        assertEquals(StartupState.Ready, startup)
    }

    @Test
    fun `a signed-in foreground refreshes requests and groups and registers push`() = runTest {
        var registered = 0
        core.session = whisp.chat.core.SessionState.SignedIn(whisp.chat.core.Account("me", "Augie", null, null))
        core.onPrepareDevice = { whisp.chat.core.DeviceInfo("dev") }
        core.onOutbox = { emptyList() }
        core.onRefreshInbox = { emptyList() }
        core.onFriendRequests = { core.calls += "friendRequests"; emptyList() }
        core.onGroups = { core.calls += "groups"; emptyList() }
        val bootstrapper = SessionBootstrapper(core, { _, _ -> }, backgroundScope, registerPush = { registered += 1 })

        bootstrapper.onForeground()
        bootstrapper.startup.first { it is StartupState.Ready }
        kotlinx.coroutines.yield()

        assertTrue("friendRequests" in core.calls)
        assertTrue("groups" in core.calls)
        assertTrue(registered >= 1)
    }
}
