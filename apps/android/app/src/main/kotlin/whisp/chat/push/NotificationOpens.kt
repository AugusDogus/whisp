package whisp.chat.push

import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.map
import whisp.chat.core.NotificationTarget
import whisp.chat.core.SessionState
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.data.UiError
import whisp.chat.data.friendSnapshots
import whisp.chat.ui.app.Route

/** A tap lives only in this process. Even two taps on the same alert are distinct attempts. */
@MainThread
class NotificationOpens(private val core: WhispCoreInterface) {
    class Request internal constructor(val target: NotificationTarget, accountId: String?, val error: UiError? = null) {
        var accountId = accountId
            internal set
        val isMessage = target is NotificationTarget.Whisp || target is NotificationTarget.GroupWhisp
    }

    var pending by mutableStateOf<Request?>(null)
        private set

    /** Presentation only. Only the refreshed inbox can authorize opening a delivery. */
    internal fun senderPreview(accountId: String, senderId: String) =
        core.friendSnapshots().map { friends ->
            if (signedInAs(accountId)) friends.firstOrNull { it.id == senderId } else null
        }

    fun open(target: NotificationTarget) {
        pending = when (val session = core.sessionState()) {
            SessionState.Unknown -> Request(target, null)
            SessionState.SignedOut -> null
            is SessionState.SignedIn -> Request(target, session.account.id)
        }
    }

    fun cancel(request: Request? = pending) {
        if (pending === request) pending = null
    }

    fun onStop(changingConfigurations: Boolean) {
        if (!changingConfigurations) cancel()
    }

    fun retry(request: Request) {
        if (pending === request && request.error != null) pending = Request(request.target, request.accountId)
    }

    /** Rotation cancels the graph's coroutine but leaves the tap for its replacement. */
    suspend fun resolve(request: Request, accountId: String, navigate: (List<Route>) -> Unit) {
        if (pending !== request || request.error != null) return
        if (request.accountId != null && request.accountId != accountId) return cancel(request)
        if (!signedInAs(accountId)) return cancel(request)
        request.accountId = accountId

        val result = CoreOutcome.of("open notification") { routesFor(core, request.target) }
        // A slow native call can finish after Back, sign-out or a newer tap.
        currentCoroutineContext().ensureActive()
        if (pending !== request) return
        if (!signedInAs(accountId)) return cancel(request)
        when (result) {
            is CoreOutcome.Success -> {
                pending = null
                navigate(result.value)
            }
            is CoreOutcome.Failure -> pending = Request(request.target, accountId, result.error)
        }
    }

    private fun signedInAs(id: String) = (core.sessionState() as? SessionState.SignedIn)?.account?.id == id
}
