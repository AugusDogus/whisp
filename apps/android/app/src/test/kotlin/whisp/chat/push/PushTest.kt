package whisp.chat.push

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import whisp.chat.core.GroupSummary
import whisp.chat.core.InboxItem
import whisp.chat.core.MediaKind
import whisp.chat.core.NotificationTarget
import whisp.chat.core.PushRegistration
import whisp.chat.core.PushService
import whisp.chat.feature.viewer.ViewerItem
import whisp.chat.feature.send.SendTarget
import whisp.chat.core.Friend
import whisp.chat.core.FriendsListener
import whisp.chat.core.Subscription
import whisp.chat.testing.FakeCore
import whisp.chat.ui.app.Route
import java.time.Instant

class PushTest {
    private class FakeEnvironment(
        override val configured: Boolean = true,
        var permission: Boolean = true,
        var token: String? = "fcm-1",
    ) : PushEnvironment {
        override fun permitted() = permission
        override suspend fun fcmToken() = token
        override val installationId = "install-1"
        override val appId = "whisp.chat"
        override val expoProjectId = "eas-1"
        override var expoPushToken: String? = null
    }

    private var friends = emptyList<Friend>()
    private val core = object : FakeCore() {
        override fun subscribeFriends(listener: FriendsListener): Subscription {
            listener.onFriendsChanged(friends)
            return super.subscribeFriends(listener)
        }
    }

    @Test
    fun `registers the FCM token with the install and project and keeps the Expo token`() = runTest {
        var sent: PushRegistration? = null
        core.onRegisterPushToken = { sent = it; "ExponentPushToken[x]" }
        val environment = FakeEnvironment()

        val expo = PushRegistrar(core, environment).register()

        assertEquals(PushRegistration("fcm-1", PushService.Fcm, "install-1", "whisp.chat", "eas-1"), sent)
        assertEquals("ExponentPushToken[x]", expo)
        assertEquals("ExponentPushToken[x]", environment.expoPushToken)
    }

    @Test
    fun `nothing is registered without permission or configuration`() = runTest {
        assertNull(PushRegistrar(core, FakeEnvironment(permission = false)).register())
        assertNull(PushRegistrar(core, FakeEnvironment(configured = false)).register())
    }

    @Test
    fun `unregistering releases the stored Expo token`() = runTest {
        val environment = FakeEnvironment().apply { expoPushToken = "ExponentPushToken[x]" }

        PushRegistrar(core, environment).unregister()

        assertEquals(listOf("unregisterPushToken:ExponentPushToken[x]"), core.calls)
        assertNull(environment.expoPushToken)
    }

    @Test
    fun `a whisp notification opens only what the refreshed inbox lists, oldest first`() = runTest {
        val now = Instant.parse("2026-12-05T12:00:00Z")
        core.onRefreshForNotification = {}
        core.onRefreshInbox = {
            listOf(
                InboxItem("d2", "m2", "u1", "Avery", now, MediaKind.PHOTO),
                InboxItem("d9", "m9", "u2", "Bea", now, MediaKind.PHOTO),
                InboxItem("d1", "m1", "u1", "Avery", now.minusSeconds(60), MediaKind.VIDEO),
            )
        }

        val routes = routesFor(core, NotificationTarget.Whisp("u1", "d2"))
        // refreshForNotification(.Whisp) also fetches the inbox.
        assertEquals(0, core.calls.count { it == "refreshForNotification" })

        assertEquals(
            listOf(
                Route.Friends,
                Route.Viewer(
                    listOf(
                        ViewerItem("d1", "u1", "Avery", receivedAtMillis = now.minusSeconds(60).toEpochMilli()),
                        ViewerItem("d2", "u1", "Avery", receivedAtMillis = now.toEpochMilli()),
                    ),
                ),
            ),
            routes,
        )
    }

    @Test
    fun `a whisp from a friend can be replied to from the viewer`() = runTest {
        val now = Instant.parse("2026-12-05T12:00:00Z")
        core.onRefreshForNotification = {}
        core.onRefreshInbox = { listOf(InboxItem("d1", "m1", "u1", "Avery", now, MediaKind.PHOTO)) }
        friends = listOf(Friend("u1", "Avery", "https://cdn.example/a.png", 4u))

        val routes = routesFor(core, NotificationTarget.Whisp("u1", "d1"))

        val reply = SendTarget.Friend("u1", "Avery", "https://cdn.example/a.png")
        assertEquals(
            listOf(
                Route.Friends,
                Route.Viewer(listOf(ViewerItem("d1", "u1", "Avery", reply, "https://cdn.example/a.png", now.toEpochMilli()))),
            ),
            routes,
        )
    }

    @Test
    fun `a whisp that is no longer listed lands on friends`() = runTest {
        core.onRefreshForNotification = {}
        core.onRefreshInbox = { emptyList() }

        assertEquals(listOf(Route.Friends), routesFor(core, NotificationTarget.Whisp("u1", null)))
    }

    @Test
    fun `group and friend notifications go to the group and add friends`() = runTest {
        core.onRefreshForNotification = {}
        core.onRefreshInbox = { emptyList() }
        core.onGroups = { listOf(GroupSummary("g1", "crew", 3u, emptyList(), null, false, 1u)) }

        assertEquals(listOf(Route.Friends, Route.Group("g1", "crew")), routesFor(core, NotificationTarget.GroupWhisp("g1")))
        assertEquals(listOf(Route.Friends, Route.AddFriends()), routesFor(core, NotificationTarget.FriendRequest(null)))
        assertEquals(listOf(Route.Friends), routesFor(core, NotificationTarget.FriendAccepted))
    }
}
