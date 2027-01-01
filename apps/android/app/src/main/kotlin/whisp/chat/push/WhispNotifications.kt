package whisp.chat.push

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.LruCache
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.json.JSONException
import org.json.JSONObject
import whisp.chat.MainActivity
import whisp.chat.R
import whisp.chat.core.NotificationTarget
import whisp.chat.ui.theme.WhispSignal

/** Notification channels, display, and the tap intent that carries the push payload. */
object WhispNotifications {
    const val CHANNEL_MESSAGES = "whisp-messages"
    const val CHANNEL_FRIENDS = "whisp-friends"
    const val EXTRA_PAYLOAD = "whisp.notification.payload"

    private const val EXTRA_DELIVERY = "whisp.notification.delivery"

    // FCM can land just after the viewer wins the claim. Keep only recent ids in memory.
    private val viewed = LruCache<String, Unit>(128)

    /** Serialize with show so a new alert can't replace the one we're about to cancel. */
    @Synchronized
    fun dismissViewed(context: Context, deliveryId: String) {
        viewed.put(deliveryId, Unit)
        val manager = context.getSystemService(NotificationManager::class.java)
        // Expo's Android tag survives Firebase auto-display, including on the fallback channel.
        val firebaseTag = "whisp.delivery:$deliveryId"
        for (posted in manager.activeNotifications) {
            val notification = posted.notification
            val shownByApp = notification.channelId == CHANNEL_MESSAGES &&
                notification.extras.getString(EXTRA_DELIVERY) == deliveryId
            if (posted.tag == firebaseTag || shownByApp) {
                manager.cancel(posted.tag, posted.id)
            }
        }
    }

    fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(CHANNEL_MESSAGES, context.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = context.getString(R.string.channel_messages_description) },
                NotificationChannel(CHANNEL_FRIENDS, context.getString(R.string.channel_friends), NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = context.getString(R.string.channel_friends_description) },
            ),
        )
    }

    /** Shows a push. Title and text are whatever the server wrote; whisp media never is. */
    @Synchronized
    fun show(context: Context, target: NotificationTarget, title: String?, text: String?, payload: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val deliveryId = when (target) {
            is NotificationTarget.Whisp -> target.deliveryId
            is NotificationTarget.GroupWhisp -> groupDeliveryId(payload)
            is NotificationTarget.FriendRequest,
            NotificationTarget.FriendAccepted,
            is NotificationTarget.Replayed,
            NotificationTarget.UpdateRequired,
            -> null
        }
        if (deliveryId != null && viewed.get(deliveryId) != null) return
        val channel = when (target) {
            is NotificationTarget.Whisp,
            is NotificationTarget.GroupWhisp,
            is NotificationTarget.Replayed,
            NotificationTarget.UpdateRequired,
            -> CHANNEL_MESSAGES
            is NotificationTarget.FriendRequest, NotificationTarget.FriendAccepted -> CHANNEL_FRIENDS
        }
        val open = Intent(context, MainActivity::class.java)
            .setAction(ACTION_OPEN)
            .putExtra(EXTRA_PAYLOAD, payload)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val id = notificationId(target)
        val tap = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(WhispSignal.toArgb())
            .setContentTitle(title ?: context.getString(R.string.notification_fallback_title))
            .setContentText(text ?: context.getString(R.string.notification_new_whisp))
            .setCategory(if (channel == CHANNEL_MESSAGES) NotificationCompat.CATEGORY_MESSAGE else NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)
            .apply { if (deliveryId != null) extras.putString(EXTRA_DELIVERY, deliveryId) }
            .setContentIntent(tap)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (_: SecurityException) {
            // Permission revoked between the check and now: nothing to show.
        }
    }

    // Group navigation needs only groupId. Expo also sends deliveryId in its JSON body.
    private fun groupDeliveryId(payload: String): String? = try {
        val data = JSONObject(payload)
        val body = when (val raw = data.opt("body")) {
            is String -> JSONObject(raw)
            is JSONObject -> raw
            else -> data
        }
        (body.opt("deliveryId") as? String)?.takeIf { it.isNotEmpty() }
    } catch (_: JSONException) {
        null
    }

    /** Whisps from one sender or group replace each other instead of stacking. */
    private fun notificationId(target: NotificationTarget): Int = when (target) {
        is NotificationTarget.Whisp -> "whisp:${target.senderId}".hashCode()
        is NotificationTarget.GroupWhisp -> "group:${target.groupId}".hashCode()
        is NotificationTarget.FriendRequest -> "request:${target.requestId}".hashCode()
        NotificationTarget.FriendAccepted -> "accepted".hashCode()
        is NotificationTarget.Replayed -> "replay:${target.senderId}".hashCode()
        NotificationTarget.UpdateRequired -> "update-required".hashCode()
    }

    /**
     * The push payload behind a tapped notification: ours (shown by
     * [WhispMessagingService]) or one the system displayed itself while the app was
     * in the background, whose data arrives as intent extras.
     */
    fun payload(intent: Intent): String? {
        intent.getStringExtra(EXTRA_PAYLOAD)?.let { return it }
        val extras = intent.extras ?: return null
        if (!extras.containsKey("body") && !extras.containsKey("type")) return null
        return JSONObject().apply { extras.stringEntries().forEach { (key, value) -> put(key, value) } }.toString()
    }

    private fun Bundle.stringEntries(): List<Pair<String, String>> =
        keySet().mapNotNull { key -> getString(key)?.let { key to it } }

    private const val ACTION_OPEN = "whisp.chat.OPEN_NOTIFICATION"
}
