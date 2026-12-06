package whisp.chat.ui.components

import whisp.chat.core.FailureReason
import whisp.chat.core.Friend
import whisp.chat.core.FriendActivity
import whisp.chat.core.GroupSummary
import whisp.chat.core.MediaKind
import whisp.chat.core.PendingSendState

/**
 * The one ring vocabulary every avatar speaks (design spec 3.2): ember means
 * unseen and waiting, ash means seen or stalled. One state per avatar, so dense
 * rows stay readable.
 */
sealed interface AvatarRing {
    /** Unopened whisps from them; [kind] is the newest one's (violet for video). */
    data class Unread(val count: Int, val kind: MediaKind?) : AvatarRing

    /** A whisp to them is uploading ([retrying] = waiting to try again). */
    data class Sending(val retrying: Boolean) : AvatarRing

    /** A send to them stopped and waits for the user (offline, blocked). */
    data object Paused : AvatarRing

    data object Failed : AvatarRing

    /** They have not opened what you sent. */
    data object Sent : AvatarRing

    /** Their app cannot receive encrypted whisps yet. */
    data object NeedsUpdate : AvatarRing

    /** Opened, seen or idle: a plain face. */
    data object None : AvatarRing

    companion object {
        fun of(friend: Friend): AvatarRing {
            val activity = friend.activity
            val unread = friend.unreadCount.toInt()
            return when {
                unread > 0 -> Unread(unread, (activity as? FriendActivity.Received)?.takeIf { it.unread }?.mediaKind)
                !friend.encryptionReady -> NeedsUpdate
                activity is FriendActivity.SendFailed ->
                    if (activity.failure == FailureReason.RECIPIENT_UPDATE_REQUIRED) NeedsUpdate else Failed
                activity is FriendActivity.Sending -> when (activity.state) {
                    PendingSendState.UPLOADING -> Sending(retrying = false)
                    PendingSendState.RETRYING -> Sending(retrying = true)
                    PendingSendState.BLOCKED -> Paused
                }
                activity is FriendActivity.Sent && !activity.opened -> Sent
                else -> None
            }
        }

        fun of(group: GroupSummary): AvatarRing {
            val unread = group.unreadCount.toInt()
            return if (unread > 0) Unread(unread, null) else None
        }
    }
}

/** Unread intensity by count: 1 = 0.5, 2 = 0.75, 3+ = 1.0 (halo and glow strength). */
fun unreadIntensity(count: Int): Float = when {
    count <= 0 -> 0f
    count == 1 -> 0.5f
    count == 2 -> 0.75f
    else -> 1f
}
