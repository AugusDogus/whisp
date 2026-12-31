package whisp.chat.ui.app

import androidx.compose.runtime.mutableStateOf
import androidx.navigation3.runtime.NavKey
import org.junit.Assert.assertEquals
import org.junit.Test
import whisp.chat.feature.send.SendTarget
import whisp.chat.feature.viewer.ViewerItem

class NavigatorTest {
    private val camera = mutableListOf<NavKey>(Route.Camera)
    private val friends = mutableListOf<NavKey>(Route.Friends)
    private val profile = mutableListOf<NavKey>(Route.Profile)
    private val navigator = Navigator(
        stacks = mapOf(TopLevel.Camera to camera, TopLevel.Friends to friends, TopLevel.Profile to profile),
        current = mutableStateOf(TopLevel.Camera),
    )
    private val viewer = Route.Viewer(listOf(ViewerItem("d1", "u1", "maya")))

    @Test
    fun `a top-level root sits on the camera, so back from it lands on the camera`() {
        navigator.select(TopLevel.Friends)
        assertEquals(listOf(Route.Camera, Route.Friends), navigator.entries)

        navigator.back()

        assertEquals(TopLevel.Camera, navigator.topLevel)
        assertEquals(listOf(Route.Camera), navigator.entries)
    }

    @Test
    fun `each destination keeps its own stack across switches`() {
        navigator.select(TopLevel.Friends)
        navigator.push(Route.Friends, Route.AddFriends())
        navigator.select(TopLevel.Profile)
        navigator.push(Route.Profile, Route.Devices)

        navigator.select(TopLevel.Friends)

        assertEquals(listOf(Route.Camera, Route.Friends, Route.AddFriends()), navigator.entries)
        assertEquals(NavChange.TopLevel, navigator.change)
    }

    @Test
    fun `reselecting a destination returns to its root`() {
        navigator.select(TopLevel.Friends)
        navigator.push(Route.Friends, Route.AddFriends())

        navigator.select(TopLevel.Friends)

        assertEquals(listOf(Route.Camera, Route.Friends), navigator.entries)
    }

    @Test
    fun `a push from a screen that is no longer on top is ignored`() {
        navigator.select(TopLevel.Friends)
        navigator.push(Route.Friends, Route.AddFriends())

        navigator.push(Route.Friends, Route.CreateGroup)

        assertEquals(Route.AddFriends(), navigator.top)
    }

    @Test
    fun `reply opens the camera aimed at the sender and the spent viewer is gone`() {
        navigator.select(TopLevel.Friends)
        navigator.push(Route.Friends, viewer)

        navigator.reply(viewer, SendTarget.Friend("u1", "maya"))

        assertEquals(listOf(Route.Camera), navigator.entries)
        assertEquals(SendTarget.Friend("u1", "maya"), navigator.cameraTarget.value)
        // Back on Friends there is the list, not the viewer that was replied from.
        navigator.select(TopLevel.Friends)
        assertEquals(listOf(Route.Camera, Route.Friends), navigator.entries)
    }

    @Test
    fun `a notification viewer opens over the current destination`() {
        navigator.openNotification(listOf(Route.Friends, viewer))

        assertEquals(TopLevel.Camera, navigator.topLevel)
        assertEquals(listOf(Route.Camera, viewer), navigator.entries)
    }

    @Test
    fun `a notification for a group goes on the friends stack`() {
        navigator.select(TopLevel.Profile)

        navigator.openNotification(listOf(Route.Friends, Route.Group("g1", "crew")))

        assertEquals(TopLevel.Friends, navigator.topLevel)
        assertEquals(listOf(Route.Camera, Route.Friends, Route.Group("g1", "crew")), navigator.entries)
    }

    @Test
    fun `a friend notification over a viewer does not leave it to reopen`() {
        navigator.select(TopLevel.Profile)
        navigator.openNotification(listOf(Route.Friends, viewer))

        navigator.openNotification(listOf(Route.Friends, Route.AddFriends()))

        assertEquals(listOf(Route.Camera, Route.Friends, Route.AddFriends()), navigator.entries)
        navigator.select(TopLevel.Profile)
        assertEquals(listOf(Route.Camera, Route.Profile), navigator.entries)
    }

    @Test
    fun `an add link over a viewer does not leave it to reopen`() {
        navigator.push(Route.Camera, viewer)

        navigator.openFromFriends(Route.AddFriends("maya"))

        assertEquals(listOf(Route.Camera, Route.Friends, Route.AddFriends("maya")), navigator.entries)
        navigator.select(TopLevel.Camera)
        assertEquals(listOf(Route.Camera), navigator.entries)
    }

    @Test
    fun `on the home pager the roots are one page and pushed screens sit on it`() {
        assertEquals(listOf(Route.Home), navigator.pagedEntries)
        navigator.select(TopLevel.Friends)
        navigator.push(Route.Friends, Route.AddFriends())

        assertEquals(listOf(Route.Home, Route.AddFriends()), navigator.pagedEntries)
    }

    @Test
    fun `swiping to a destination shows its root, but settling where a tap already went keeps its stack`() {
        navigator.select(TopLevel.Profile)
        navigator.push(Route.Profile, Route.Devices)
        navigator.select(TopLevel.Camera)

        navigator.settle(TopLevel.Profile)

        assertEquals(TopLevel.Profile, navigator.topLevel)
        assertEquals(listOf(Route.Home), navigator.pagedEntries)

        navigator.push(Route.Profile, Route.Devices)
        navigator.settle(TopLevel.Profile)

        assertEquals(listOf(Route.Home, Route.Devices), navigator.pagedEntries)
    }
}
