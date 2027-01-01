package whisp.chat.push

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import whisp.chat.core.NotificationTarget
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.data.friendSnapshots
import whisp.chat.feature.send.SendTarget
import whisp.chat.feature.viewer.ViewerItem
import whisp.chat.ui.app.Route

/**
 * Where a tapped notification leads, above the camera. Push data is only a hint:
 * whisp-core refreshes what it affects, and whisps open only from the
 * authenticated inbox (Expo `useMessageFromNotification`), so an old push cannot
 * bypass a block or reopen a viewed whisp.
 */
suspend fun routesFor(core: WhispCoreInterface, target: NotificationTarget): List<Route> {
    return when (target) {
        is NotificationTarget.Whisp -> {
            // This also publishes the friend rows. Read that snapshot without another network request.
            val inbox = core.refreshInbox().filter { it.senderId == target.senderId }
            if (inbox.isEmpty()) return listOf(Route.Friends)
            val friend = core.friendSnapshots().first().firstOrNull { it.id == target.senderId }
            val items = inbox
                .sortedBy { it.receivedAt }
                .map {
                    ViewerItem(
                        it.deliveryId,
                        it.senderId,
                        it.senderName,
                        replyTo = friend?.let { f -> SendTarget.Friend(f.id, f.name, f.imageUrl) },
                        senderImageUrl = friend?.imageUrl,
                        receivedAtMillis = it.receivedAt.toEpochMilli(),
                    )
                }
            listOf(Route.Friends, Route.Viewer(items))
        }
        is NotificationTarget.GroupWhisp -> coroutineScope {
            val inbox = async { core.refreshInbox() }
            val group = core.groups().firstOrNull { it.id == target.groupId }
            inbox.await()
            if (group == null) listOf(Route.Friends) else listOf(Route.Friends, Route.Group(group.id, group.name))
        }
        is NotificationTarget.FriendRequest, NotificationTarget.FriendAccepted, is NotificationTarget.Replayed -> {
            CoreOutcome.of("refreshForNotification") { core.refreshForNotification(target) }
            if (target is NotificationTarget.FriendRequest) listOf(Route.Friends, Route.AddFriends()) else listOf(Route.Friends)
        }
        NotificationTarget.UpdateRequired -> emptyList()
    }
}
