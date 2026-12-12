package whisp.chat.feature.friends

import whisp.chat.core.Friend
import whisp.chat.core.FriendActivity
import whisp.chat.ui.components.AvatarRing
import java.time.Instant

/** How friends are ordered on screen; the core's order is not meant for display. */
object FriendOrder {
    /**
     * The Friends list: whoever has whisps waiting, then sends in flight or stuck
     * (they may need you), then the latest exchange, then name.
     */
    val list: Comparator<Friend> = compareBy<Friend> { listTier(AvatarRing.of(it)) }
        .thenByDescending { lastActivityAt(it) ?: Instant.MIN }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }

    /** The send picker: friends who can get whisps (latest exchange first), then those who must update. */
    val picker: Comparator<Friend> = compareBy<Friend> { !it.encryptionReady }
        .thenByDescending { lastActivityAt(it) ?: Instant.MIN }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }

    /** When the latest exchange happened; null for sends still on this device. */
    fun lastActivityAt(friend: Friend): Instant? = when (val activity = friend.activity) {
        is FriendActivity.Received -> activity.at
        is FriendActivity.Sent -> activity.at
        is FriendActivity.Sending, is FriendActivity.SendFailed, null -> null
    }

    private fun listTier(ring: AvatarRing): Int = when (ring) {
        is AvatarRing.Unread -> 0
        is AvatarRing.Sending, AvatarRing.Paused, AvatarRing.Failed -> 1
        else -> 2
    }
}
