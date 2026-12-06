package whisp.chat.push

import whisp.chat.core.NotificationTarget
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.feature.viewer.ViewerItem
import whisp.chat.ui.app.Route

/**
 * Where a tapped notification leads, above the camera. Push data is only a hint:
 * whisp-core refreshes what it affects, and whisps open only from the
 * authenticated inbox (Expo `useMessageFromNotification`), so an old push cannot
 * bypass a block or reopen a viewed whisp.
 */
suspend fun routesFor(core: WhispCoreInterface, target: NotificationTarget): List<Route> {
    CoreOutcome.of { core.refreshForNotification(target) }
    return when (target) {
        is NotificationTarget.Whisp -> {
            val inbox = (CoreOutcome.of { core.refreshInbox() } as? CoreOutcome.Success)?.value.orEmpty()
            val items = inbox.filter { it.senderId == target.senderId }
                .sortedBy { it.receivedAt }
                .map { ViewerItem(it.deliveryId, it.senderId, it.senderName) }
            if (items.isEmpty()) listOf(Route.Friends) else listOf(Route.Friends, Route.Viewer(items))
        }
        is NotificationTarget.GroupWhisp -> {
            val groups = (CoreOutcome.of { core.groups() } as? CoreOutcome.Success)?.value.orEmpty()
            val group = groups.firstOrNull { it.id == target.groupId }
            if (group == null) listOf(Route.Friends) else listOf(Route.Friends, Route.Group(group.id, group.name))
        }
        is NotificationTarget.FriendRequest -> listOf(Route.Friends, Route.AddFriends)
        NotificationTarget.FriendAccepted -> listOf(Route.Friends)
    }
}
