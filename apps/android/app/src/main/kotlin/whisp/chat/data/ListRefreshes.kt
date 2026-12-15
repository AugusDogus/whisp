package whisp.chat.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import whisp.chat.core.CoreException
import whisp.chat.core.FriendRequest
import whisp.chat.core.GroupSummary
import whisp.chat.core.InboxItem
import whisp.chat.core.OutboxItem
import whisp.chat.core.SessionState
import whisp.chat.core.WhispCoreInterface

/**
 * The list refreshes several callers start at once, shared: a caller that
 * arrives while the same refresh runs for the same account waits for it
 * instead of sending another request. At a cold launch the foreground
 * follow-up ([SessionBootstrapper]) and the warm Friends page both refresh the
 * inbox, groups, requests and outbox. Every result still reaches the core's
 * listeners; only the duplicate request and its main-thread decoding go away.
 *
 * The first caller runs the refresh in its own coroutine, so cancelling it
 * cancels the request as before; anyone waiting then runs it again.
 */
class ListRefreshes(private val core: WhispCoreInterface) {
    private val inbox = SingleFlight<List<InboxItem>>()
    private val groups = SingleFlight<List<GroupSummary>>()
    private val requests = SingleFlight<List<FriendRequest>>()
    private val outbox = SingleFlight<List<OutboxItem>>()

    suspend fun refreshInbox(): List<InboxItem> = inbox.run(account()) { core.refreshInbox() }

    suspend fun groups(): List<GroupSummary> = groups.run(account()) { core.groups() }

    suspend fun friendRequests(): List<FriendRequest> = requests.run(account()) { core.friendRequests() }

    suspend fun outbox(): List<OutboxItem> = outbox.run(account()) { core.outbox() }

    private fun account(): String? = (core.sessionState() as? SessionState.SignedIn)?.account?.id
}

/** One shared run of a refresh at a time, per account. */
internal class SingleFlight<T> {
    private class Flight<T>(val account: String?, val result: CompletableDeferred<Result<T>>)

    private val lock = Any()
    private var current: Flight<T>? = null

    suspend fun run(account: String?, block: suspend () -> T): T {
        while (true) {
            val mine = CompletableDeferred<Result<T>>()
            val joined = synchronized(lock) {
                // Completing or cancelling can resume a waiter inline before finally runs.
                val running = current?.takeIf { it.account == account && it.result.isActive }?.result
                if (running == null) current = Flight(account, mine)
                running
            }
            if (joined != null) {
                try {
                    return joined.await().getOrThrow()
                } catch (e: CancellationException) {
                    // The caller running it was cancelled: run it here, unless this caller was too.
                    if (!currentCoroutineContext().isActive) throw e
                    continue
                }
            }
            try {
                val value = block()
                mine.complete(Result.success(value))
                return value
            } catch (e: CoreException) {
                mine.complete(Result.failure(e))
                throw e
            } catch (e: Throwable) {
                mine.cancel(CancellationException("The shared refresh stopped", e))
                throw e
            } finally {
                synchronized(lock) {
                    if (current?.result === mine) current = null
                }
            }
        }
    }
}
