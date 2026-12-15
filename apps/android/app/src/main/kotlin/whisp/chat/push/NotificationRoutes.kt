package whisp.chat.push

import whisp.chat.core.NotificationTarget
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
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
    CoreOutcome.of("refreshForNotification") { core.refreshForNotification(target) }
    return when (target) {
        is NotificationTarget.Whisp -> {
            val inbox = (CoreOutcome.of("refreshInbox") { core.refreshInbox() } as? CoreOutcome.Success)?.value.orEmpty()
            // Reply goes to the sender only when they are a friend you can send to.
            val friend = (CoreOutcome.of("friends") { core.friends() } as? CoreOutcome.Success)?.value.orEmpty()
                .firstOrNull { it.id == target.senderId }
            val items = inbox.filter { it.senderId == target.senderId }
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
            if (items.isEmpty()) listOf(Route.Friends) else listOf(Route.Friends, Route.Viewer(items))
        }
        is NotificationTarget.GroupWhisp -> {
            val groups = (CoreOutcome.of("groups") { core.groups() } as? CoreOutcome.Success)?.value.orEmpty()
            val group = groups.firstOrNull { it.id == target.groupId }
            if (group == null) listOf(Route.Friends) else listOf(Route.Friends, Route.Group(group.id, group.name))
        }
        is NotificationTarget.FriendRequest -> listOf(Route.Friends, Route.AddFriends())
        NotificationTarget.FriendAccepted -> listOf(Route.Friends)
    }
}
