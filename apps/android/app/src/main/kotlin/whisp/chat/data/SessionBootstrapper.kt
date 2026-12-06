package whisp.chat.data

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
 * register for push when permitted.
 */
class SessionBootstrapper(
    private val core: WhispCoreInterface,
    private val sends: SendScheduling,
    private val scope: CoroutineScope,
    /** Push registration, which only runs once notifications are permitted. */
    private val registerPush: suspend () -> Unit = {},
    /** Runs before the first restore: the Expo data import. Must not throw. */
    private val beforeRestore: suspend () -> Unit = {},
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

    /** Call from the activity's `onStart`; safe to call repeatedly. */
    fun onForeground() {
        scope.launch { mutex.withLock { run() } }
    }

    private suspend fun run() {
        if (_startup.value !is StartupState.Ready) {
            beforeRestore()
            try {
                withContext(Dispatchers.IO) { core.purgePlaintext() }
            } catch (e: CoreException) {
                // A leftover that cannot be removed must not block startup; the next
                // launch tries again. The viewer still deletes what it opens.
                Log.w(TAG, "Purging leftover plaintext failed: ${e.message}")
            }
            _startup.value = try {
                core.restoreSession()
                StartupState.Ready
            } catch (e: CoreException) {
                // Locked: the next foreground (after unlock) tries again.
                StartupState.Failed(UiError.from(e))
            }
        }
        val session = core.sessionState() as? SessionState.SignedIn ?: return
        preparedAccountId = session.account.id
        // Each step is independent; a stub or an offline server must not block the rest.
        ignoring { core.prepareDevice() }
        ignoring {
            core.outbox()
                .filter { it.status is OutboxStatus.Sending }
                .forEach { sends.enqueue(it.jobId, SendStart.Resume) }
        }
        ignoring { core.refreshInbox() }
        ignoring { core.friendRequests() }
        ignoring { core.groups() }
        registerPush()
    }

    private suspend fun ignoring(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CoreException) {
            // Best effort: screens load and surface their own errors. Logged for diagnosis.
            Log.w(TAG, "Foreground refresh step failed: ${e.message}")
        }
    }

    private companion object {
        const val TAG = "WhispBootstrap"
    }
}
