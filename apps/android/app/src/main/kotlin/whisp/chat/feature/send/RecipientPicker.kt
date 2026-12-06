package whisp.chat.feature.send

import whisp.chat.core.Friend
import whisp.chat.data.UiError

sealed interface FriendsState {
    data object Loading : FriendsState

    data class Loaded(val friends: List<Friend>) : FriendsState

    data class Failed(val error: UiError) : FriendsState
}

sealed interface SendStatus {
    data object Idle : SendStatus

    data object Enqueueing : SendStatus

    data class Failed(val error: UiError) : SendStatus
}

/** Who the current photo goes to. Only exists while a photo is being reviewed. */
data class RecipientPicker(
    val friends: FriendsState = FriendsState.Loading,
    val query: String = "",
    /** Selection order is kept so chips read in the order friends were picked. */
    val selectedIds: List<String> = emptyList(),
    val send: SendStatus = SendStatus.Idle,
) {
    val visibleFriends: List<Friend>
        get() {
            val all = (friends as? FriendsState.Loaded)?.friends.orEmpty()
            val needle = query.trim()
            return if (needle.isEmpty()) all else all.filter { it.name.contains(needle, ignoreCase = true) }
        }

    val selectedFriends: List<Friend>
        get() {
            val byId = (friends as? FriendsState.Loaded)?.friends.orEmpty().associateBy { it.id }
            return selectedIds.mapNotNull(byId::get)
        }
}
