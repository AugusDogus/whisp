package whisp.chat.feature.friends

import whisp.chat.core.FriendHistoryPage
import whisp.chat.core.HistoryFilter
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome

internal class HistorySource(private val core: WhispCoreInterface) {
    fun cached(id: String) = core.cachedFriendHistory(id)
    suspend fun load(id: String, filter: HistoryFilter, cursor: String?) =
        CoreOutcome.action("friendHistory") { core.friendHistory(id, filter, cursor) }

    suspend fun refresh(id: String, filter: HistoryFilter, previous: FriendHistoryPage) =
        CoreOutcome.of("refreshFriendHistory") { core.refreshFriendHistory(id, filter, previous) }

    suspend fun media(id: String, page: FriendHistoryPage) =
        CoreOutcome.of("historyMedia") { core.historyMedia(id, page) }
}
