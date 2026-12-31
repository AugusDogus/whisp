package whisp.chat.ui.app

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.NavKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import whisp.chat.core.Friend
import whisp.chat.feature.send.SendTarget

/** The three top-level destinations in the navigation bar; Camera is the start. */
enum class TopLevel(val root: Route) {
    Friends(Route.Friends),
    Camera(Route.Camera),
    Profile(Route.Profile),
}

/** What the last back stack change was, so the display can pick its transition. */
enum class NavChange { Push, Pop, TopLevel }

/**
 * Back stacks of the signed-in graph: one per [TopLevel] destination (the Nav3
 * multiple-back-stacks pattern), flattened for `NavDisplay` with the camera root
 * underneath, so back from the Friends or Profile root lands on Camera.
 *
 * The outgoing screen stays tappable during a transition, so every push names the
 * screen it comes [from] and is ignored unless that screen is still on top.
 */
class Navigator(
    private val stacks: Map<TopLevel, MutableList<NavKey>>,
    private val current: MutableState<TopLevel> = mutableStateOf(TopLevel.Camera),
    private val _cameraTarget: MutableStateFlow<SendTarget?> = MutableStateFlow(null),
    historyCamera: MutableState<Boolean> = mutableStateOf(false),
    private val openingMessage: () -> Boolean = { false },
) {
    init {
        TopLevel.entries.forEach { tab ->
            require(stacks[tab]?.firstOrNull() == tab.root) { "The ${tab.name} stack must start at ${tab.root}." }
        }
    }

    /** Set when the camera was opened for a friend or group; cleared after a send or by the user. */
    val cameraTarget: StateFlow<SendTarget?> = _cameraTarget.asStateFlow()

    private val lastChange = mutableStateOf(NavChange.Push)

    /** Read inside transition specs: fade-through for top-level switches, slides otherwise. */
    val change: NavChange get() = lastChange.value

    val topLevel: TopLevel get() = current.value

    private val stack: MutableList<NavKey> get() = stacks.getValue(current.value)

    /** What `NavDisplay` shows: the camera root under the selected destination's stack. */
    val entries: List<NavKey>
        get() = when (val tab = current.value) {
            TopLevel.Camera -> stacks.getValue(TopLevel.Camera).toList()
            else -> listOf<NavKey>(Route.Camera) + stacks.getValue(tab)
        }

    val top: NavKey? get() = stack.lastOrNull()

    /** The current destination shows its root, nothing pushed on it. */
    val atRoot: Boolean get() = stack.size == 1

    /** What `NavDisplay` shows on phones: the home pager (every root) under what the current root pushed. */
    val pagedEntries: List<NavKey> get() = listOf<NavKey>(Route.Home) + stack.drop(1)

    /**
     * The home pager came to rest on [tab]. A swipe arrives at its root; when a tap
     * already selected [tab] (the pager is catching up), its stack stays.
     */
    fun settle(tab: TopLevel) {
        if (tab == current.value) return
        lastChange.value = NavChange.TopLevel
        popToRoot(stacks.getValue(tab))
        current.value = tab
    }

    /** Selects a destination; reselecting the current one returns to its root. */
    fun select(tab: TopLevel) {
        lastChange.value = NavChange.TopLevel
        if (tab == current.value) {
            popToRoot(stack)
        } else {
            current.value = tab
        }
    }

    fun push(from: Route, to: Route) {
        if (to is Route.Viewer && openingMessage()) return
        if (stack.lastOrNull() == from) {
            lastChange.value = NavChange.Push
            stack.add(to)
        }
    }

    /** Swaps [from] for [to] when [from] is on top (a finished form opening its result). */
    fun replace(from: Route, to: Route) {
        if (stack.lastOrNull() == from) {
            lastChange.value = NavChange.Push
            stack[stack.lastIndex] = to
        }
    }

    /** Leaves a group's screens: back to the Friends root. */
    fun leaveGroupScreens() {
        lastChange.value = NavChange.Pop
        popToRoot(stacks.getValue(TopLevel.Friends))
        current.value = TopLevel.Friends
    }

    /** Pops [route] if it is on top. */
    fun pop(route: Route) {
        if (stack.lastOrNull() == route) back()
    }

    /** System back: pops the current stack, or returns to Camera from another root. */
    fun back() {
        if (stack.size > 1) {
            lastChange.value = NavChange.Pop
            stack.removeAt(stack.lastIndex)
        } else if (current.value != TopLevel.Camera) {
            lastChange.value = NavChange.Pop
            current.value = TopLevel.Camera
        }
    }

    var composingFromHistory by historyCamera
        private set

    fun openHistoryCamera(friend: Friend) {
        if (top != Route.Friends) return
        openCamera(SendTarget.Friend(friend.id, friend.name, friend.imageUrl))
        composingFromHistory = true
    }

    fun cancelHistoryCamera() {
        if (!composingFromHistory || top != Route.Camera) return
        clearCameraTarget()
        select(TopLevel.Friends)
    }

    /** To the camera root, optionally aimed at [target]. */
    fun openCamera(target: SendTarget? = null) {
        composingFromHistory = false
        _cameraTarget.value = target
        lastChange.value = if (current.value == TopLevel.Camera) NavChange.Pop else NavChange.TopLevel
        popToRoot(stacks.getValue(TopLevel.Camera))
        current.value = TopLevel.Camera
    }

    /**
     * Reply from [viewer]: the spent viewer leaves its stack (returning there must
     * not reopen it), then the camera opens aimed at [target].
     */
    fun reply(viewer: Route.Viewer, target: SendTarget) {
        stacks.values.forEach { stack -> stack.removeAll { it == viewer } }
        openCamera(target)
    }

    fun clearCameraTarget() {
        composingFromHistory = false
        _cameraTarget.value = null
    }

    /** Opens Friends at [route] (Add friends from an empty send sheet). */
    fun openFromFriends(route: Route) {
        if (composingFromHistory) clearCameraTarget()
        dropViewers()
        val friends = stacks.getValue(TopLevel.Friends)
        popToRoot(friends)
        friends.add(route)
        lastChange.value = NavChange.TopLevel
        current.value = TopLevel.Friends
    }

    /**
     * A tapped notification ([routes] start at Friends): a viewer opens over the
     * current destination; anything else goes on the Friends stack.
     */
    fun openNotification(routes: List<Route>) {
        val viewer = routes.lastOrNull() as? Route.Viewer
        if (viewer != null) {
            if (stack.lastOrNull() is Route.Viewer) stack.removeAt(stack.lastIndex)
            lastChange.value = NavChange.Push
            stack.add(viewer)
            return
        }
        if (composingFromHistory) clearCameraTarget()
        dropViewers()
        val friends = stacks.getValue(TopLevel.Friends)
        popToRoot(friends)
        friends.addAll(routes.dropWhile { it == Route.Friends })
        lastChange.value = NavChange.TopLevel
        current.value = TopLevel.Friends
    }

    /** Pops back to the first [route] on the current stack, if any. */
    fun popTo(route: Route) {
        val index = stack.indexOf(route)
        if (index < 0) return
        lastChange.value = NavChange.Pop
        while (stack.size > index + 1) stack.removeAt(stack.lastIndex)
    }

    /** Switching away ends a viewing: returning to its stack must not open those whisps again. */
    private fun dropViewers() {
        stacks.values.forEach { stack -> stack.removeAll { it is Route.Viewer } }
    }

    private fun popToRoot(stack: MutableList<NavKey>) {
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
    }
}
