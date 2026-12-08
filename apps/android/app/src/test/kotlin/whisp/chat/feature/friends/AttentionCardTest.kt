package whisp.chat.feature.friends

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.FailureReason
import whisp.chat.core.MediaKind
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxStatus
import whisp.chat.ui.theme.WhispTheme
import java.time.Instant

/**
 * Content contract 4, Needs attention: each card offers only what the core can
 * do. A paused send can be retried but not cleared, so it shows Retry alone.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class AttentionCardTest {
    @get:Rule
    val compose = createComposeRule()

    private fun card(status: OutboxStatus) {
        val item = OutboxItem("j", MediaKind.PHOTO, listOf("u-omar"), Instant.EPOCH, status, groupId = null, recipients = emptyList())
        compose.setContent {
            WhispTheme { AttentionCard(item, "Omar Haddad", listOf("Omar Haddad"), onRetry = {}, onDismiss = {}) }
        }
    }

    private fun assertActions(retry: Int, dismiss: Int, gotIt: Int) {
        compose.onAllNodesWithText("Retry").assertCountEquals(retry)
        compose.onAllNodesWithText("Dismiss").assertCountEquals(dismiss)
        compose.onAllNodesWithText("Got it").assertCountEquals(gotIt)
    }

    @Test
    fun `a paused send offers Retry alone`() {
        card(OutboxStatus.Blocked("paused", FailureReason.DEVICE_UNAVAILABLE))
        assertActions(retry = 1, dismiss = 0, gotIt = 0)
    }

    @Test
    fun `a failed send offers Dismiss`() {
        card(OutboxStatus.Failed("failed", FailureReason.OFFLINE))
        assertActions(retry = 0, dismiss = 1, gotIt = 0)
    }

    @Test
    fun `a send waiting on an update offers Got it`() {
        card(OutboxStatus.Failed("failed", FailureReason.RECIPIENT_UPDATE_REQUIRED))
        assertActions(retry = 0, dismiss = 0, gotIt = 1)
    }
}
