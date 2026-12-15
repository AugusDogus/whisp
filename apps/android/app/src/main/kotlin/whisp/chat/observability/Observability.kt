package whisp.chat.observability

import androidx.annotation.VisibleForTesting
import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import whisp.chat.BuildConfig
import whisp.chat.core.Account
import whisp.chat.core.SessionState
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.outboxSnapshots
import whisp.chat.data.sessionStates

/**
 * Crash reporting (Sentry) and analytics (PostHog) for the app. Both stay off unless
 * the build provides their keys (see [ObservabilitySettings]); every entry point is
 * then a no-op, so the app works the same without them.
 *
 * Integration:
 * 1. `Observability.start(this)` first in `WhispApplication.onCreate`, so crashes
 *    during startup are reported.
 * 2. `Observability.observe(container.core, container.applicationScope)` once the
 *    container exists: identifies the account on sign-in, resets on sign-out, and
 *    records send failures from the outbox.
 * 3. `TrackScreen(Screen.of(...))` in the composables that pick the visible screen.
 * 4. `Observability.record(error, "…")` where the app catches a core error it does
 *    not otherwise surface.
 */
object Observability {
    private const val TAG = "WhispObservability"

    @Volatile
    private var settings: ObservabilitySettings? = null

    @Volatile
    private var observing = false

    fun start(context: Context) {
        if (settings != null) return
        val parsed = ObservabilitySettings.parse(
            sentryDsn = BuildConfig.SENTRY_DSN,
            postHogApiKey = BuildConfig.POSTHOG_API_KEY,
            postHogHost = BuildConfig.POSTHOG_HOST,
            sessionReplay = BuildConfig.POSTHOG_SESSION_REPLAY,
            isDebug = BuildConfig.DEBUG,
        )
        settings = parsed
        parsed.issues.forEach { Log.e(TAG, it.message) }
        parsed.sentry?.let { CrashReporting.start(context, it) }
        parsed.postHog?.let { Analytics.start(context, it) }
    }

    fun observe(core: WhispCoreInterface, scope: CoroutineScope) {
        val settings = settings ?: return
        if (!settings.enabled || observing) return
        observing = true
        val crashReporting = settings.sentry != null
        val analytics = settings.postHog != null
        scope.launch(Dispatchers.Main.immediate) {
            val identity = IdentityTracker()
            core.sessionStates().collect { state ->
                when (val change = identity.next(state)) {
                    is IdentityTracker.Change.Identify -> {
                        if (crashReporting) CrashReporting.setUser(change.account.id)
                        if (analytics) {
                            if (change.previousAccount) Analytics.reset()
                            Analytics.identify(change.account)
                        }
                    }
                    IdentityTracker.Change.Reset -> {
                        if (crashReporting) CrashReporting.setUser(null)
                        if (analytics) Analytics.resetIfIdentified()
                    }
                    null -> Unit
                }
            }
        }
        if (crashReporting) {
            scope.launch {
                val outbox = OutboxTelemetry()
                core.outboxSnapshots().collect { items -> outbox.records(items).forEach(CrashReporting::record) }
            }
        }
    }

    /** A screen became visible: a navigation breadcrumb and an analytics screen event. */
    fun screen(screen: Screen) {
        val settings = settings ?: return
        if (settings.sentry != null) CrashReporting.record(TelemetryRecord.screen(screen))
        settings.postHog?.let { Analytics.screen(screen, it.sessionReplay) }
    }

    /**
     * Tests only: receives every [record] as if crash reporting were configured
     * (`whisp.chat.testing.TelemetryRule`).
     */
    @VisibleForTesting
    @Volatile
    internal var testSink: ((TelemetryRecord) -> Unit)? = null

    /**
     * Records a caught failure as a breadcrumb or event (see [TelemetryRecord]).
     * [action] is a code literal; only the error's kind and operation are kept.
     */
    fun record(error: Throwable, action: String) {
        if (error is kotlinx.coroutines.CancellationException) return
        if (testSink == null && settings?.sentry == null) return
        record(TelemetryRecord.error(error, action))
    }

    internal fun actionFailed(error: Throwable, action: String) {
        if (error is kotlinx.coroutines.CancellationException) return
        if (testSink == null && settings?.sentry == null) return
        record(TelemetryRecord.actionFailure(error, action))
    }

    internal fun record(record: TelemetryRecord) {
        testSink?.let { return it(record) }
        if (settings?.sentry == null) return
        CrashReporting.record(record)
    }
}

/** Reports [screen] each time it becomes the visible screen. */
@Composable
fun TrackScreen(screen: Screen) {
    LaunchedEffect(screen) { Observability.screen(screen) }
}

/**
 * Turns session states into identity changes: identify once per account, reset when
 * the session ends. The first signed-out state also resets, in case an earlier run
 * ended signed in (a session revoked while whisp was closed).
 */
class IdentityTracker {
    sealed interface Change {
        /** [previousAccount] is true when another account was identified before. */
        data class Identify(val account: Account, val previousAccount: Boolean) : Change

        data object Reset : Change
    }

    private sealed interface Known {
        data object Nothing : Known

        data object SignedOut : Known

        data class SignedIn(val id: String) : Known
    }

    private var known: Known = Known.Nothing

    fun next(state: SessionState): Change? = when (state) {
        SessionState.Unknown -> null
        is SessionState.SignedIn -> {
            val next = Known.SignedIn(state.account.id)
            if (known == next) {
                null
            } else {
                val previous = known
                known = next
                Change.Identify(state.account, previousAccount = previous is Known.SignedIn)
            }
        }
        SessionState.SignedOut -> if (known == Known.SignedOut) {
            null
        } else {
            known = Known.SignedOut
            Change.Reset
        }
    }
}
