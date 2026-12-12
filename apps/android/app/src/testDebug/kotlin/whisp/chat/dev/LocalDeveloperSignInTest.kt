package whisp.chat.dev

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import whisp.chat.core.Account
import whisp.chat.core.CoreException
import whisp.chat.data.UiError
import whisp.chat.testing.FakeCore

class LocalDeveloperSignInTest {
    @Test
    fun `local origins are loopback, the emulator host, and private networks`() {
        listOf(
            "http://10.0.2.2:3000",
            "http://localhost:3000",
            "http://127.0.0.1:3000",
            "http://192.168.1.20:3000",
            "http://172.20.0.4:3000",
            "http://10.1.2.3",
            "http://[::1]:3000",
        ).forEach { assertTrue(it, isLocalOrigin(it)) }
        listOf(
            "https://whisp.chat",
            "https://preview.example",
            "http://172.32.0.1:3000",
            "http://8.8.8.8",
            "",
        ).forEach { assertFalse(it, isLocalOrigin(it)) }
    }

    @Test
    fun `no developer sign-in for a remote backend`() {
        assertNull(developerSignIn(FakeCore(), TestScope(), "https://preview.example"))
        assertNotNull(developerSignIn(FakeCore(), TestScope(), "http://10.0.2.2:3000"))
    }

    @Test
    fun `signs in with the trimmed token and returns to idle`() = runTest(StandardTestDispatcher()) {
        val core = FakeCore().apply { onDevSession = { Account("u1", "alice", null, "alice") } }
        val dev = LocalDeveloperSignIn(core, this)

        dev.signIn("  abc.def \n")
        assertEquals(DevSignInState.Signing, dev.state.value)
        advanceUntilIdle()

        assertEquals(listOf("signInWithDevSession:abc.def"), core.calls)
        assertEquals(DevSignInState.Idle, dev.state.value)
    }

    @Test
    fun `a rejected token is reported and nothing else happens`() = runTest(StandardTestDispatcher()) {
        val core = FakeCore().apply { onDevSession = { throw CoreException.Network("connection refused") } }
        val dev = LocalDeveloperSignIn(core, this)

        dev.signIn("bad")
        advanceUntilIdle()

        val failed = dev.state.value as DevSignInState.Failed
        assertEquals(UiError.Offline, failed.error)
    }

    @Test
    fun `a blank token is ignored`() = runTest(StandardTestDispatcher()) {
        val core = FakeCore()
        val dev = LocalDeveloperSignIn(core, this)

        dev.signIn("   ")
        advanceUntilIdle()

        assertTrue(core.calls.isEmpty())
        assertEquals(DevSignInState.Idle, dev.state.value)
    }
}
