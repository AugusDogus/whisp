package whisp.chat.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.launch
import org.json.JSONObject
import whisp.chat.appContainer
import whisp.chat.core.parseNotification
import whisp.chat.data.CoreOutcome

/**
 * Handles foreground and data-only pushes. Firebase displays background notification
 * messages itself, using the delivery tag set by the API.
 */
class WhispMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        val container = applicationContext.appContainer
        container.applicationScope.launch { container.push.register(token) }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val payload = JSONObject(message.data as Map<*, *>).toString()
        val target = parseNotification(payload) ?: return
        val data = message.data
        WhispNotifications.show(
            context = applicationContext,
            target = target,
            title = data["title"] ?: message.notification?.title,
            text = data["message"] ?: message.notification?.body,
            payload = payload,
        )
        val container = applicationContext.appContainer
        // Refreshes what the push affects so badges and lists are current on open.
        container.applicationScope.launch { CoreOutcome.of("refreshForNotification") { container.core.refreshForNotification(target) } }
    }
}
