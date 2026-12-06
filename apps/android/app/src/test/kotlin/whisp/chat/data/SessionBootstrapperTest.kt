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
}
