package whisp.chat.observability

import androidx.navigation3.runtime.NavKey
import whisp.chat.ui.app.AppState
import whisp.chat.ui.app.Route

/**
 * The screen names sent to analytics. They reuse the Expo app's route names
 * (`RootStackParamList`, `MainTabParamList`) so dashboards keep working across the
 * rewrite, and never contain ids. Keep in sync with the iOS `Screen`.
 */
enum class Screen(val routeName: String) {
    SPLASH("Splash"),
    LOGIN("Login"),
    ONBOARDING("Onboarding"),
    CAMERA("Camera"),
    MEDIA("Media"),
    VIEWER("Viewer"),
    FRIENDS("Friends"),
    ADD_FRIENDS("AddFriends"),

    /** A friend's profile (Android: its screen, or the long-press friend menu on the friends list). */
    FRIEND_PROFILE("FriendProfile"),
    GROUP("Group"),
    GROUP_SETTINGS("GroupSettings"),
    GROUP_ADD_MEMBERS("GroupAddMembers"),
    CREATE_GROUP("CreateGroup"),
    PROFILE("Profile"),
    ACCOUNT("Account"),
    NOTIFICATIONS("Notifications"),
    DEVICES("Devices"),
    ENCRYPTION_RECOVERY("EncryptionRecovery"),
    BLOCKED_ACCOUNTS("BlockedAccounts"),

    /** The Sending list under Profile. */
    OUTBOX("Outbox"),
    ;

    /**
     * Screens that show the camera feed or someone's photo or video. Session replay is
     * paused on them, whatever its masking would cover.
     */
    val showsMedia: Boolean get() = this == CAMERA || this == MEDIA || this == VIEWER

    companion object {
        /** The screen for a top-level state; null when signed in (use [of] with the route). */
        fun of(state: AppState): Screen? = when (state) {
            AppState.Loading, is AppState.StartupFailed -> SPLASH
            AppState.SignedOut -> LOGIN
            is AppState.SignedIn -> null
        }

        /** The signed-in screen: onboarding, or the top of the back stack. */
        fun of(onboarded: Boolean, top: NavKey?, hasCapture: Boolean = false, friendProfileOpen: Boolean = false): Screen {
            if (!onboarded) return ONBOARDING
            return when (top) {
                null, Route.Camera -> if (hasCapture) MEDIA else CAMERA
                Route.Friends -> if (friendProfileOpen) FRIEND_PROFILE else FRIENDS
                is Route.AddFriends -> ADD_FRIENDS
                is Route.Viewer -> VIEWER
                is Route.Group -> GROUP
                is Route.GroupSettings -> GROUP_SETTINGS
                is Route.GroupAddMembers -> GROUP_ADD_MEMBERS
                Route.CreateGroup -> CREATE_GROUP
                Route.Profile -> PROFILE
                Route.Account -> ACCOUNT
                Route.Notifications -> NOTIFICATIONS
                Route.Devices -> DEVICES
                Route.EncryptionRecovery -> ENCRYPTION_RECOVERY
                Route.BlockedAccounts -> BLOCKED_ACCOUNTS
                Route.Sending -> OUTBOX
                is Route.FriendProfile -> FRIEND_PROFILE
                // A key from outside the signed-in graph: report the root rather than guess.
                else -> CAMERA
            }
        }
    }
}
