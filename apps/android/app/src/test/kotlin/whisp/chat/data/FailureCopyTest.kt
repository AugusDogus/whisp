package whisp.chat.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.core.CoreException
import whisp.chat.core.FailureReason

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class FailureCopyTest {
    private val resources = ApplicationProvider.getApplicationContext<Application>().resources

    @Test
    fun `friends who need to update are named when every name is known`() {
        assertEquals(
            "Sam needs to update whisp before they can get encrypted whisps.",
            FailureCopy.needsUpdate(resources, listOf("Sam")),
        )
        assertEquals(
            "Sam, Riley, and Quinn need to update whisp before they can get encrypted whisps.",
            FailureCopy.needsUpdate(resources, listOf("Sam", "Riley", "Quinn")),
        )
        assertEquals("Someone you picked needs to update whisp first.", FailureCopy.needsUpdate(resources, emptyList()))
    }

    @Test
    fun `names are all or nothing`() {
        val names = mapOf("u1" to "Sam", "u2" to "Riley")
        assertEquals(listOf("Sam", "Riley"), FailureCopy.knownNames(listOf("u1", "u2"), names::get))
        assertEquals(emptyList<String>(), FailureCopy.knownNames(listOf("u1", "u9"), names::get))
    }

    @Test
    fun `sends are worded from the stable reason, with a fallback per state`() {
        assertEquals(
            "This whisp expired before it could send. Take it again.",
            FailureCopy.send(resources, FailureReason.EXPIRED, paused = false),
        )
        assertEquals(
            "This whisp is paused until you retry it.",
            FailureCopy.send(resources, FailureReason.UNKNOWN, paused = true),
        )
        assertEquals(
            "This whisp couldn't be sent. Try sending it again.",
            FailureCopy.send(resources, FailureReason.UNKNOWN, paused = false),
        )
        assertEquals(
            "Sam needs to update whisp before they can get encrypted whisps.",
            FailureCopy.send(resources, FailureReason.RECIPIENT_UPDATE_REQUIRED, paused = true, names = listOf("Sam")),
        )
    }

    @Test
    fun `an inbox outage explains what may be missing without protocol details`() {
        for (failure in listOf(null, FailureReason.UNKNOWN, FailureReason.SERVER_UNAVAILABLE)) {
            val error = UiError.from(CoreException.Server("messages.inbox", 500u, "diagnostic", failure))
            assertEquals("Couldn't refresh your inbox", error.title(resources))
            assertEquals("New whisps may be missing. Try again in a moment.", error.message(resources))
            assertEquals(true, error.retryable)
        }
    }

    @Test
    fun `a server failure with a stable reason shows plain wording, not the server text`() {
        val error = UiError.from(CoreException.Server("open_whisp", 409u, "Message already viewed", FailureReason.ALREADY_VIEWED))

        assertEquals(UiError.Failure(FailureReason.ALREADY_VIEWED), error)
        assertEquals("You already opened this whisp.", error.message(resources))
        assertFalse(error.retryable)
    }

    @Test
    fun `a whisp sent before this phone was set up waits for its key without a retry`() {
        val error = UiError.from(
            CoreException.Server("mls.delivery", 412u, "Sent before this device joined", FailureReason.SENT_BEFORE_DEVICE),
        )

        assertEquals(UiError.Failure(FailureReason.SENT_BEFORE_DEVICE), error)
        assertEquals("Check back in a bit.", error.message(resources))
        assertFalse(error.retryable)
    }

    @Test
    fun `an incomplete invitation needs another device or a resend`() {
        val error = UiError.from(CoreException.ProtocolFailure("missing Welcome tree", "diagnostic"))
        assertFalse(error.retryable)
        assertEquals(
            "This phone can't decrypt this whisp. It stays unread. Try another device or ask the sender to send it again.",
            error.message(resources),
        )
    }

    @Test
    fun `an unfinished Expo import asks for a restart instead of showing the core's text`() {
        // whisp-core's refusal to create a new identity while the Expo import is pending.
        val error = UiError.from(
            CoreException.ProtocolFailure(
                "encryption setup",
                "whisp is still moving this account's encryption from the previous version of the app. Restart whisp to finish the update, then try again; whisps from before the update are kept",
            ),
        )

        assertEquals(UiError.FinishingUpdate, error)
        assertEquals(
            "Finishing your upgrade. Restart whisp to finish, then try again. whisps from before the update are kept.",
            error.message(resources),
        )
        assertFalse(error.retryable)
    }
}
