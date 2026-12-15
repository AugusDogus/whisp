package whisp.chat.observability

import android.content.Context
import io.sentry.Breadcrumb
import io.sentry.Sentry
import io.sentry.SentryEvent
import io.sentry.SentryLevel
import io.sentry.android.core.SentryAndroid
import io.sentry.protocol.Message
import io.sentry.protocol.User

/**
 * Sentry crash and error reporting (sentry-android), replacing `@sentry/react-native`
 * (org whisplabs, project whisp). Mirrors the Expo app's options except personal data:
 * no default PII, no screenshots or view hierarchy (they would capture whisps), no
 * session replay, and everything scrubbed in `beforeSend`.
 */
object CrashReporting {
    fun start(context: Context, settings: ObservabilitySettings.Sentry) {
        SentryAndroid.init(context) { options ->
            options.dsn = settings.dsn
            options.environment = settings.environment
            options.isSendDefaultPii = false
            options.isEnableUserInteractionBreadcrumbs = false
            options.isAttachScreenshot = false
            options.isAttachViewHierarchy = false
            options.sessionReplay.sessionSampleRate = 0.0
            options.sessionReplay.onErrorSampleRate = 0.0
            options.setBeforeSend { event, _ -> scrub(event) }
            options.setBeforeBreadcrumb { breadcrumb, _ -> scrub(breadcrumb) }
        }
    }

    private val recent = RecentReports()

    fun setUser(id: String?) {
        recent.clear()
        Sentry.setUser(id?.let { User().apply { this.id = it } })
    }

    fun record(record: TelemetryRecord) {
        when (record.delivery) {
            TelemetryRecord.Delivery.BREADCRUMB -> Sentry.addBreadcrumb(breadcrumb(record))
            TelemetryRecord.Delivery.EVENT -> if (recent.accept(record)) Sentry.captureEvent(event(record))
        }
    }

    fun breadcrumb(record: TelemetryRecord): Breadcrumb = Breadcrumb().apply {
        level = level(record.level)
        category = record.category
        message = record.message
        record.data.forEach { (key, value) -> setData(key, value) }
    }

    fun event(record: TelemetryRecord): SentryEvent = SentryEvent().apply {
        level = level(record.level)
        message = Message().apply { formatted = record.message }
        record.data.forEach { (key, value) -> setTag(key, value) }
        setTag("category", record.category)
        fingerprints = record.fingerprint
    }

    /**
     * Removes personal data from an event about to be sent. Keeps stack traces, SDK
     * contexts (device model, OS, app version) and the user id.
     */
    fun scrub(event: SentryEvent): SentryEvent {
        event.message?.let { message ->
            message.formatted = message.formatted?.let(TelemetryScrubber::scrub)
            message.message = message.message?.let(TelemetryScrubber::scrub)
            message.params = null
        }
        event.exceptions?.forEach { exception -> exception.value = exception.value?.let(TelemetryScrubber::scrub) }
        event.transaction = event.transaction?.let(TelemetryScrubber::scrub)
        event.serverName = null
        event.tags?.keys?.toList()?.forEach { key ->
            val value = event.getTag(key) ?: return@forEach
            event.setTag(key, if (TelemetryScrubber.isSensitive(key)) TelemetryScrubber.REDACTED else TelemetryScrubber.scrub(value))
        }
        event.extras?.keys?.toList()?.forEach { key ->
            event.setExtra(key, TelemetryScrubber.scrubEntry(key, event.getExtra(key)) ?: TelemetryScrubber.REDACTED)
        }
        event.breadcrumbs = event.breadcrumbs?.map(::scrub)
        event.request?.let { request ->
            request.url = request.url?.let(TelemetryScrubber::scrubUrl)
            request.queryString = null
            request.fragment = null
            request.cookies = null
            request.headers = null
            request.data = null
            request.envs = null
        }
        event.contexts.device?.name = null
        event.user = event.user?.id?.let { id -> User().apply { this.id = id } }
        return event
    }

    fun scrub(breadcrumb: Breadcrumb): Breadcrumb {
        breadcrumb.message = breadcrumb.message?.let(TelemetryScrubber::scrub)
        breadcrumb.data.keys.toList().forEach { key ->
            breadcrumb.setData(key, TelemetryScrubber.scrubEntry(key, breadcrumb.getData(key)) ?: TelemetryScrubber.REDACTED)
        }
        return breadcrumb
    }

    private fun level(level: TelemetryRecord.Level): SentryLevel = when (level) {
        TelemetryRecord.Level.INFO -> SentryLevel.INFO
        TelemetryRecord.Level.WARNING -> SentryLevel.WARNING
        TelemetryRecord.Level.ERROR -> SentryLevel.ERROR
    }
}

/** Suppress the same handled failure during a retry burst, never SDK crashes. */
internal class RecentReports {
    private val times = linkedMapOf<TelemetryRecord, Long>()

    @Synchronized
    fun accept(record: TelemetryRecord, now: Long = System.nanoTime()): Boolean {
        times.entries.removeAll { now - it.value >= 30_000_000_000L }
        if (record in times) return false
        if (times.size >= 64) times.remove(times.keys.first())
        times[record] = now
        return true
    }

    @Synchronized
    fun clear() = times.clear()
}
