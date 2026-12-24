package whisp.chat.dev

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.core.HistoryFilter

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ReceiptCoreTest {
    @Test
    fun openedDeliveriesUpdateFriendsAndHistoryUntilTheInboxIsEmpty() = runTest {
        val core = ReceiptCore(ApplicationProvider.getApplicationContext(), backgroundScope)
        val inbox = core.refreshInbox()
        assertTrue(inbox.isNotEmpty())
        for (item in inbox.sortedBy { it.receivedAt }) {
            core.acknowledgeViewed(item.deliveryId)
            val remaining = core.refreshInbox().count { it.senderId == item.senderId }
            assertEquals(remaining.toUInt(), core.friends().single { it.id == item.senderId }.unreadCount)
            val history = core.friendHistory(item.senderId, HistoryFilter.RECEIVED, null)
            assertNotNull(history.entries.single { it.id == item.deliveryId }.openedAt)
        }
        assertTrue(core.refreshInbox().isEmpty())
        assertTrue(core.friends().all { it.unreadCount == 0u })
    }
}
