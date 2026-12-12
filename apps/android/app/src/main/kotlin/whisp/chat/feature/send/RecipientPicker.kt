package whisp.chat.feature.send

import whisp.chat.core.Friend
import whisp.chat.core.GroupSummary
import whisp.chat.data.UiError
import whisp.chat.feature.friends.FriendOrder

sealed interface FriendsState {
    data object Loading : FriendsState

    data class Loaded(val friends: List<Friend>, val groups: List<GroupSummary> = emptyList()) : FriendsState

    data class Failed(val error: UiError) : FriendsState
}

/** Why the server will not take a send from this account right now. */
enum class SendRefusal {
    /** `SafetyStatus.Suspended`: sharing is suspended (receiving still works). */
    Suspended,

    /** `SafetyStatus.Unavailable`: the account could not be verified. */
    Unverified,
}

sealed interface SendStatus {
    data object Idle : SendStatus

    /** Checking `safetyStatus`, then enqueueing. */
    data object Enqueueing : SendStatus

    /** The current content policy must be accepted first (Expo "Accept terms to send"). */
    data class TermsRequired(val saving: Boolean = false, val error: UiError? = null) : SendStatus

    data class Refused(val reason: SendRefusal) : SendStatus

    data class Failed(val error: UiError) : SendStatus
}

/**
 * Who the current capture goes to. Only exists while a capture is being reviewed.
 * Either friends (any number) or one group, as in the Expo send panel: picking a
 * group clears the friends and picking a friend clears the group.
 */
data class RecipientPicker(
    val friends: FriendsState = FriendsState.Loading,
    val query: String = "",
    /** Selection order is kept so chips read in the order friends were picked. */
    val selectedIds: List<String> = emptyList(),
    val selectedGroupId: String? = null,
    val send: SendStatus = SendStatus.Idle,
) {
    private val loaded get() = friends as? FriendsState.Loaded

    /** Matching friends in [FriendOrder.picker]: who can get whisps first, needs-update last. */
    val visibleFriends: List<Friend>
        get() {
            val all = loaded?.friends.orEmpty()
            val needle = query.trim()
            val matches = if (needle.isEmpty()) all else all.filter { it.name.contains(needle, ignoreCase = true) }
            return matches.sortedWith(FriendOrder.picker)
        }

    val visibleGroups: List<GroupSummary>
        get() {
            val all = loaded?.groups.orEmpty()
            val needle = query.trim()
            return if (needle.isEmpty()) all else all.filter { it.name.contains(needle, ignoreCase = true) }
        }

    val selectedFriends: List<Friend>
        get() {
            val byId = loaded?.friends.orEmpty().associateBy { it.id }
            return selectedIds.mapNotNull(byId::get)
        }

    val selectedGroup: GroupSummary?
        get() = selectedGroupId?.let { id -> loaded?.groups?.firstOrNull { it.id == id } }

    val hasRecipients: Boolean get() = selectedIds.isNotEmpty() || selectedGroupId != null

    val busy: Boolean
        get() = send == SendStatus.Enqueueing || (send as? SendStatus.TermsRequired)?.saving == true

    /** Friends who need to update whisp (Expo "Needs update") can be unpicked but not picked. */
    fun toggleFriend(friendId: String): RecipientPicker {
        val picked = friendId in selectedIds
        val unready = loaded?.friends?.any { it.id == friendId && !it.encryptionReady } == true
        return if (!picked && unready) this else toggled(friendId, picked)
    }

    private fun toggled(friendId: String, picked: Boolean): RecipientPicker = copy(
        selectedIds = if (picked) selectedIds - friendId else selectedIds + friendId,
        selectedGroupId = null,
        send = settled(),
    )

    fun toggleGroup(groupId: String): RecipientPicker = copy(
        selectedGroupId = if (selectedGroupId == groupId) null else groupId,
        selectedIds = emptyList(),
        send = settled(),
    )

    /** Changing the selection clears a previous failure. */
    private fun settled(): SendStatus = when (send) {
        is SendStatus.Failed, is SendStatus.Refused -> SendStatus.Idle
        else -> send
    }
}
