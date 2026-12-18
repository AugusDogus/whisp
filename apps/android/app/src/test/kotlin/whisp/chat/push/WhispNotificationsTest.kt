package whisp.chat.push

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Bundle
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.messaging.CommonNotificationBuilder
import com.google.firebase.messaging.NotificationParams
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import whisp.chat.core.NotificationTarget
import whisp.chat.ui.theme.WhispSignal

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class WhispNotificationsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `viewing a whisp clears its Firebase background alert without touching other deliveries`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        WhispNotifications.createChannels(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        // Firebase uses id 0 and a tag, without the app's custom notification extras.
        fun post(tag: String?): String {
            val params = Bundle().apply {
                putString("gcm.n.e", "1")
                putString("gcm.n.title", "New whisp")
                if (tag != null) putString("gcm.n.tag", tag)
            }
            val alert = CommonNotificationBuilder.createNotificationInfo(
                context, context, NotificationParams(params), WhispNotifications.CHANNEL_MESSAGES, Bundle(),
            )
            manager.notify(alert.tag, alert.id, alert.notificationBuilder.build())
            return alert.tag
        }
        post("whisp.delivery:seen")
        post("whisp.delivery:seen-later")
        val legacyTag = post(null)
        assertEquals(3, manager.activeNotifications.size)
        WhispNotifications.dismissViewed(context, "seen")
        assertEquals(setOf("whisp.delivery:seen-later", legacyTag), manager.activeNotifications.map { it.tag }.toSet())
    }

    @Test
    fun `viewing a delivery removes only its own alert and preserves a newer one from the same friend`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        WhispNotifications.createChannels(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        fun titles() = manager.activeNotifications.map { it.notification.extras.getString(Notification.EXTRA_TITLE) }.toSet()
        WhispNotifications.show(context, NotificationTarget.Whisp("a", "old"), "Old", null, "{}")
        WhispNotifications.show(context, NotificationTarget.Whisp("a", "new"), "New", null, "{}")
        WhispNotifications.show(context, NotificationTarget.Whisp("b", "other"), "Other", null, "{}")
        WhispNotifications.show(context, NotificationTarget.FriendAccepted, "Friend", null, "{}")
        WhispNotifications.dismissViewed(context, "old")
        WhispNotifications.show(context, NotificationTarget.Whisp("a", "old"), "Late duplicate", null, "{}")
        assertEquals(setOf("New", "Other", "Friend"), titles())
        WhispNotifications.dismissViewed(context, "new")
        assertEquals(setOf("Other", "Friend"), titles())
    }

    @Test
    fun `a group alert takes its delivery from the Expo body`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        WhispNotifications.createChannels(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val payload = """{"body":"{\"type\":\"message\",\"groupId\":\"g\",\"deliveryId\":\"group-item\"}"}"""
        WhispNotifications.show(context, NotificationTarget.GroupWhisp("g"), "Group", null, payload)
        WhispNotifications.dismissViewed(context, "different")
        assertEquals(1, manager.activeNotifications.size)
        WhispNotifications.dismissViewed(context, "group-item")
        assertEquals(0, manager.activeNotifications.size)
    }

    @Test
    fun `notifications use the violet signal accent`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        WhispNotifications.createChannels(context)

        WhispNotifications.show(context, NotificationTarget.Whisp("u1", "d1"), "Avery", "sent you a whisp", "{}")

        val manager = shadowOf(context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
        assertEquals(WhispSignal.toArgb(), manager.allNotifications.single().color)
    }
}
