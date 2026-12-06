package whisp.chat.ui.app

import androidx.navigation3.runtime.NavKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import whisp.chat.feature.send.SendTarget

/**
 * Back stack operations for the signed-in graph. The outgoing screen stays
 * tappable during a transition, so every push names the screen it comes [from]
 * and is ignored unless that screen is still on top (no duplicate keys).
 */
class Navigator(
    private val backStack: MutableList<NavKey>,
    private val _cameraTarget: MutableStateFlow<SendTarget?> = MutableStateFlow(null),
) {
    /** Set when the camera was opened for a friend or group; cleared after a send or by the user. */
    val cameraTarget: StateFlow<SendTarget?> = _cameraTarget.asStateFlow()

    val top: NavKey? get() = backStack.lastOrNull()

    fun push(from: Route, to: Route) {
        if (backStack.lastOrNull() == from) backStack.add(to)
    }

    /** Swaps [from] for [to] when [from] is on top (a finished form opening its result). */
    fun replace(from: Route, to: Route) {
        if (backStack.lastOrNull() == from) backStack[backStack.lastIndex] = to
    }

    /** Leaves a group's screens: back to Friends, or the camera if Friends is not open. */
    fun leaveGroupScreens() {
        if (Route.Friends in backStack) popTo(Route.Friends) else openCamera()
    }

    /** Pops [route] if it is on top. */
    fun pop(route: Route) {
        if (backStack.lastOrNull() == route && backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }

    fun back() {
        if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }

    /** Back to the root camera, optionally aimed at [target]. */
    fun openCamera(target: SendTarget? = null) {
        _cameraTarget.value = target
        while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }

    fun clearCameraTarget() {
        _cameraTarget.value = null
    }

    /** Replaces everything above the camera with [routes] (deep links). */
    fun resetTo(vararg routes: Route) {
        while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
        backStack.addAll(routes)
    }

    /** Pops back to the first [route] on the stack, if any. */
    fun popTo(route: Route) {
        val index = backStack.indexOf(route)
        if (index < 0) return
        while (backStack.size > index + 1) backStack.removeAt(backStack.lastIndex)
    }
}
