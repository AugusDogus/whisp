package whisp.chat.ui.app

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable
import whisp.chat.feature.viewer.ViewerItem

/** Destinations of the signed-in graph. Serializable so the back stack survives process death. */
@Serializable
sealed interface Route : NavKey {
    /** The root: the camera, like the Expo app's center tab. */
    @Serializable
    data object Camera : Route

    /**
     * Phones: Friends, Camera and Profile as one swipeable pager (the Expo app's
     * top tabs), under whatever those roots push.
     */
    @Serializable
    data object Home : Route

    @Serializable
    data object Friends : Route

    /** [username]: from a scanned or opened `whisp://add/<username>` link; search for them at once. */
    @Serializable
    data class AddFriends(val username: String? = null) : Route

    /**
     * [source]: the avatar it was opened from ("rail-<id>", "row-<id>"),
     * whose face flies into the viewer header; null opens without a shared element.
     * [replaySenderId]: when non-null, opens this sender's 2-minute replay batch
     * via `core.openReplay` instead of claiming new inbox deliveries.
     */
    @Serializable
    data class Viewer(
        val items: List<ViewerItem>,
        val source: String? = null,
        val replaySenderId: String? = null,
    ) : Route

    /** [autoOpenUnread]: start the viewer on the group's unread whisps once loaded (Expo `autoOpenUnread`). */
    @Serializable
    data class Group(val groupId: String, val name: String, val autoOpenUnread: Boolean = false) : Route

    @Serializable
    data class GroupSettings(val groupId: String) : Route

    @Serializable
    data class GroupAddMembers(val groupId: String) : Route

    @Serializable
    data object CreateGroup : Route

    @Serializable
    data object Profile : Route

    @Serializable
    data object Account : Route

    @Serializable
    data object Notifications : Route

    @Serializable
    data object Devices : Route

    @Serializable
    data object EncryptionRecovery : Route

    @Serializable
    data object BlockedAccounts : Route

    @Serializable
    data object Sending : Route

    /** A friend's (or group member's) profile, opened from the Friends tab. */
    @Serializable
    data class FriendProfile(val userId: String, val name: String) : Route
}
