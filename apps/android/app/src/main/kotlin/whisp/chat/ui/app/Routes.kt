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

    @Serializable
    data object Friends : Route

    @Serializable
    data object AddFriends : Route

    @Serializable
    data class Viewer(val items: List<ViewerItem>) : Route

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
}
