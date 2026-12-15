package whisp.chat.data

import whisp.chat.observability.Observability
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import whisp.chat.core.CoreException
import whisp.chat.core.OutboxStatus
import whisp.chat.core.SessionState
import whisp.chat.core.WhispCoreInterface
import whisp.chat.feature.send.SendScheduling
import whisp.chat.feature.send.SendStart

/** Whether the stored session could be loaded at startup. */
sealed interface StartupState {
    data object Starting : StartupState

    data object Ready : StartupState

    /** The session could not be read; [error] says why. Sign-in state is unknown. */
    data class Failed(val error: UiError) : StartupState
}

/**
 * Runs the contract's lifecycle: on the first foreground, purge leftover plaintext
 * and restore the session; on every foreground while signed in, top up device keys,
 * reschedule unfinished sends, refresh the inbox, requests, and groups, and
 * register for push when permitted. Between `onStart` and `onStop` it holds the
 * core's live updates, so whisps and requests that arrive while the app is open
 * appear without push.
 */
class SessionBootstrapper(
    private val core: WhispCoreInterface,
    private val sends: SendScheduling,
    private val scope: CoroutineScope,
    /** Push registration, which only runs once notifications are permitted. */
    private val registerPush: suspend () -> Unit = {},
    /** Runs before the first restore: the Expo data import. Must not throw. */
    private val beforeRestore: suspend () -> Unit = {},
    /** Shared with the Friends page, which refreshes the same lists when it opens. */
    private val refreshes: ListRefreshes = ListRefreshes(core),
) {
    private val mutex = Mutex()
    private val _startup = MutableStateFlow<StartupState>(StartupState.Starting)
    val startup: StateFlow<StartupState> = _startup.asStateFlow()

    /** Account whose signed-in follow-up already ran; guarded by [mutex]. */
    private var preparedAccountId: String? = null

    init {
        // Signing in mid-process needs the same follow-up as a foreground. The
        // SignedIn published by restoreSession during a foreground is skipped
        // because that foreground already prepared the account.
        scope.launch {
            core.sessionStates().collect { state ->
                mutex.withLock {
                    when (state) {
                        is SessionState.SignedIn -> if (state.account.id != preparedAccountId) run()
                        SessionState.SignedOut -> preparedAccountId = null
                        SessionState.Unknown -> Unit
                    }
                }
            }
        }
    }

    /** The core's foreground polling while it runs; main thread only. */
    private var liveUpdates: Job? = null

    /** Call from the activity's `onStart`; safe to call repeatedly. */
    fun onForeground() {
        if (liveUpdates?.isActive != true) {
            liveUpdates = scope.launch {
                // Closing releases the subscription, which stops the polling.
                core.startLiveUpdates().use { awaitCancellation() }
            }
        }
        scope.launch { mutex.withLock { run() } }
    }

    /** Call from the activity's `onStop`: polling stops until the next foreground. */
    fun onBackground() {
        liveUpdates?.cancel()
        liveUpdates = null
    }

    private suspend fun run() {
        if (_startup.value !is StartupState.Ready) {
            // Sweep crash leftovers during migration, before a restored session can open new media.
            _startup.value = coroutineScope {
                val purge = async(Dispatchers.IO) {
                    try {
                        core.purgePlaintext()
                    } catch (e: CoreException) {
                        // A leftover that cannot be removed must not block startup; the next
                        // launch tries again. The viewer still deletes what it opens.
                        Log.w(TAG, "Purging leftover plaintext failed: ${e.javaClass.simpleName}")
                        Observability.record(e, "purge plaintext")
                    }
                }
                beforeRestore()
                purge.await()
                try {
                    core.restoreSession()
                    StartupState.Ready
                } catch (e: CoreException) {
                    // Locked: the next foreground (after unlock) tries again.
                    Observability.actionFailed(e, "restore session")
                    StartupState.Failed(UiError.from(e))
                }
            }
        }
        val session = core.sessionState() as? SessionState.SignedIn ?: return
        preparedAccountId = session.account.id
        // Reapply the local send journal before prepareDevice uses the network, while
        // independent inbox/requests/groups refreshes and push registration start immediately.
        coroutineScope {
            val deviceMaintenance = async {
                var pending = emptyList<String>()
                ignoring("resume sends") {
                    pending = refreshes.outbox().filter { it.status is OutboxStatus.Sending }.map { it.jobId }
                }
                ignoring("prepare device") { core.prepareDevice() }
                // Recipients' new phones get the keys of whisps they haven't opened.
                ignoring("reshare sent keys") { core.reshareSentKeys() }
                if ((core.sessionState() as? SessionState.SignedIn)?.account?.id == session.account.id) {
                    pending.forEach { sends.enqueue(it, SendStart.Resume) }
                }
            }
            val inbox = async { ignoring("refresh inbox") { refreshes.refreshInbox() } }
            val requests = async { ignoring("refresh friend requests") { refreshes.friendRequests() } }
            val groups = async { ignoring("refresh groups") { refreshes.groups() } }
            val push = async { registerPush() }
            deviceMaintenance.await()
            inbox.await()
            requests.await()
            groups.await()
            push.await()
        }
    }

    /** [action] names the step in logs and crash reporting. */
    private suspend fun ignoring(action: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CoreException) {
            // Best effort: screens load and surface their own errors. Logged for diagnosis.
            Log.w(TAG, "Foreground step '$action' failed: ${e.javaClass.simpleName}")
            Observability.record(e, action)
        }
    }

    private companion object {
        const val TAG = "WhispBootstrap"
    }
}
