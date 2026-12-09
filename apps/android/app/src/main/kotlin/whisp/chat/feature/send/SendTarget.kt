package whisp.chat.feature.send

import kotlinx.serialization.Serializable

/** Who the next capture goes to when the camera was opened for someone. */
@Serializable
sealed interface SendTarget {
    val id: String
    val name: String

    /** [imageUrl]: their photo, for the faces that show who it goes to (null draws their initial). */
    @Serializable
    data class Friend(override val id: String, override val name: String, val imageUrl: String? = null) : SendTarget

    @Serializable
    data class Group(override val id: String, override val name: String) : SendTarget
}
