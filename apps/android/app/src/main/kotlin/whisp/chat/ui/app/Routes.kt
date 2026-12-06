package whisp.chat.ui.app

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** Destinations of the signed-in graph. Serializable so the back stack survives process death. */
@Serializable
sealed interface Route : NavKey {
    @Serializable
    data object Camera : Route

    @Serializable
    data object Inbox : Route

    @Serializable
    data class Viewer(val deliveryId: String, val senderName: String?) : Route
}
