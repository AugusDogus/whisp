package whisp.chat.data

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * Hands the OAuth redirect (`<scheme>://...?cookie=...`) from the activity that
 * received it to the sign-in screen that launched the Custom Tab.
 *
 * Only accepts a callback while armed, that is between [arm] (the Custom Tab sign-in
 * was launched) and [disarm] (it finished, was cancelled, or was abandoned), and
 * only the first one: any other `<scheme>://` link is dropped, so a crafted
 * `?cookie=` link cannot sign the user into someone else's account. Process-wide
 * because the activity can be recreated while the browser is open.
 */
class AuthCallbacks(private val scheme: String) {
    private val lock = Any()
    private var armed = false
    private val pending = Channel<String>(Channel.CONFLATED)

    val callbacks: Flow<String> = pending.receiveAsFlow()

    /** A Custom Tab sign-in is about to open: accept its redirect. */
    fun arm() = synchronized(lock) {
        pending.tryReceive()
        armed = true
    }

    /** No sign-in is outstanding: drop callbacks, including one not yet collected. */
    fun disarm() = synchronized(lock) {
        armed = false
        pending.tryReceive()
    }

    /** Returns true when [url] is the callback of the outstanding sign-in and was queued. */
    fun offer(urlScheme: String?, url: String): Boolean = synchronized(lock) {
        if (!armed || !urlScheme.equals(scheme, ignoreCase = true)) return false
        // Rust consumes its pending sign-in with the first callback; later ones are stale.
        armed = false
        pending.trySend(url).isSuccess
    }
}
