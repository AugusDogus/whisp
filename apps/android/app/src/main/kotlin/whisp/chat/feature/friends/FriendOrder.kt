package whisp.chat.feature.friends

import whisp.chat.core.Friend
import whisp.chat.core.FriendActivity
import whisp.chat.ui.components.AvatarRing
import java.time.Instant

/** How friends are ordered on screen; the core's order is not meant for display. */
object FriendOrder {
    /**
     * The Friends list: sends in flight or stuck (they may need you), then
     * everyone with activity strictly by latest exchange (sent or received,
     * opened or unopened), then people with no activity alphabetically.
     * The New rail at the top surfaces unopened whisps separately so opening
     * a friend's whisp does not drop them down the list.
     */
    val list: Comparator<Friend> = compareBy<Friend> { listTier(it) }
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

    private fun listTier(friend: Friend): Int = when (AvatarRing.of(friend)) {
        is AvatarRing.Sending, AvatarRing.Paused, AvatarRing.Failed -> 0
        AvatarRing.NeedsUpdate if friend.activity != null -> 0
        else -> 1
    }
}
