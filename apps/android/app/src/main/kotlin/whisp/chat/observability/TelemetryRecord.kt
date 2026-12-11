package whisp.chat.observability

import whisp.chat.core.CoreException
import whisp.chat.core.FailureReason
import whisp.chat.core.MediaKind
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxStatus
import whisp.chat.core.RecipientStatus
import whisp.chat.data.UiError

/**
 * What one failure or notable state change contributes to crash reporting: a
 * breadcrumb (context attached to later reports) or an event (a report of its own).
 * Built only from typed values (exception cases, operation names, status codes,
 * [FailureReason]), never from free text such as a server `reason` or
 * [CoreException.message], so it carries no ids, tokens, cookies, or plaintext.
 * Keep in sync with the iOS `TelemetryRecord`.
 */
data class TelemetryRecord(
    val delivery: Delivery,
    val level: Level,
    /** `core`, `send`, `navigation`, or `app`. */
    val category: String,
    /** Fixed text, for example `CoreError.Server`. */
    val message: String,
    val data: Map<String, String>,
    /** Groups events by kind and operation rather than by message text. */
    val fingerprint: List<String>,
) {
    enum class Delivery {
        /** Expected, recoverable: kept as context for the next report. */
        BREADCRUMB,

        /** Points at a bug or an unexpected server answer: reported on its own. */
        EVENT,
    }

    enum class Level { INFO, WARNING, ERROR }

    companion object {
        /** A failed core call. [action] is a literal naming what the app was doing. */
        fun coreError(error: CoreException, action: String? = null): TelemetryRecord {
            val data = mutableMapOf<String, String>()
            if (action != null) data["action"] = operationName(action)
            val kind: String
            val delivery: Delivery
            val level: Level
            when (error) {
                is CoreException.NotSignedIn -> {
                    kind = "NotSignedIn"; delivery = Delivery.BREADCRUMB; level = Level.INFO
                }
                is CoreException.Unauthorized -> {
                    kind = "Unauthorized"; delivery = Delivery.BREADCRUMB; level = Level.WARNING
                }
                is CoreException.Network -> {
                    kind = "Network"; delivery = Delivery.BREADCRUMB; level = Level.WARNING
                }
                is CoreException.Server -> {
                    kind = "Server"
                    data["operation"] = operationName(error.operation)
                    val status = error.status.toInt()
                    data["status"] = status.toString()
                    error.failure?.let { data["failure"] = it.code }
                    // A stable domain reason, or a server-side outage the server reports itself.
                    val expected = error.failure != null || status >= 500 || status == 429 || status == 408
                    delivery = if (expected) Delivery.BREADCRUMB else Delivery.EVENT
                    level = if (expected) Level.WARNING else Level.ERROR
                }
                is CoreException.SignInFailed -> {
                    kind = "SignInFailed"; delivery = Delivery.EVENT; level = Level.WARNING
                }
                is CoreException.ProtocolFailure -> {
                    // The pending Expo import is expected and shown to the user, not a bug.
                    val pendingImport = error.operation == UiError.PENDING_IMPORT_OPERATION
                    kind = "ProtocolFailure"
                    delivery = if (pendingImport) Delivery.BREADCRUMB else Delivery.EVENT
                    level = if (pendingImport) Level.WARNING else Level.ERROR
                    data["operation"] = operationName(error.operation)
                }
                is CoreException.Storage -> {
                    kind = "Storage"; delivery = Delivery.EVENT; level = Level.ERROR
                    data["operation"] = operationName(error.operation)
                }
                is CoreException.ProtectedDataUnavailable -> {
                    kind = "ProtectedDataUnavailable"; delivery = Delivery.BREADCRUMB; level = Level.INFO
                }
                is CoreException.AccountChanged -> {
                    kind = "AccountChanged"; delivery = Delivery.BREADCRUMB; level = Level.INFO
                    data["operation"] = operationName(error.operation)
                }
                is CoreException.InvalidInput -> {
                    kind = "InvalidInput"; delivery = Delivery.EVENT; level = Level.ERROR
                    data["field"] = operationName(error.field)
                }
                is CoreException.NotFound -> {
                    kind = "NotFound"; delivery = Delivery.BREADCRUMB; level = Level.INFO
                }
                is CoreException.NotImplemented -> {
                    kind = "NotImplemented"; delivery = Delivery.EVENT; level = Level.WARNING
                    data["operation"] = operationName(error.operation)
                }
            }
            data["error"] = kind
            return TelemetryRecord(
                delivery = delivery,
                level = level,
                category = "core",
                message = "CoreError.$kind",
                data = data,
                fingerprint = listOf("core-error", kind, data["operation"] ?: data["field"] ?: ""),
            )
        }

        /**
         * A failure that did not come from the core. Only the exception's class is kept;
         * its message may contain anything.
         */
        fun error(error: Throwable, action: String? = null): TelemetryRecord {
            if (error is CoreException) return coreError(error, action)
            val type = error.javaClass.name
            val data = buildMap {
                put("error", type)
                if (action != null) put("action", operationName(action))
            }
            return TelemetryRecord(
                delivery = Delivery.EVENT,
                level = Level.ERROR,
                category = "app",
                message = "Error.$type",
                data = data,
                fingerprint = listOf("app-error", type),
            )
        }

        /** A route change, as a breadcrumb for the next report. */
        fun screen(screen: Screen): TelemetryRecord = TelemetryRecord(
            delivery = Delivery.BREADCRUMB,
            level = Level.INFO,
            category = "navigation",
            message = screen.routeName,
            data = emptyMap(),
            fingerprint = emptyList(),
        )

        /**
         * Operation and field names are code-defined (`mls.publish`, `send job`) but
         * scrubbed and capped in case one ever embeds a value.
         */
        private fun operationName(raw: String): String = TelemetryScrubber.scrub(raw).take(80)
    }
}

/** The stable code, matching the server's `error.data.reason` and iOS. */
val FailureReason.code: String
    get() = when (this) {
        FailureReason.OFFLINE -> "offline"
        FailureReason.SIGNED_OUT -> "signed_out"
        FailureReason.SHARING_RESTRICTED -> "sharing_restricted"
        FailureReason.DEVICE_UNAVAILABLE -> "device_unavailable"
        FailureReason.RECIPIENT_UPDATE_REQUIRED -> "recipient_update_required"
        FailureReason.RECIPIENTS_CHANGED -> "recipients_changed"
        FailureReason.EXPIRED -> "expired"
        FailureReason.ALREADY_VIEWED -> "already_viewed"
        FailureReason.SENT_BEFORE_DEVICE -> "sent_before_device"
        FailureReason.NOT_DELIVERED -> "not_delivered"
        FailureReason.REJECTED -> "rejected"
        FailureReason.SERVER_UNAVAILABLE -> "server_unavailable"
        FailureReason.COMPRESSION -> "compression"
        FailureReason.STORAGE -> "storage"
        FailureReason.UNKNOWN -> "unknown"
    }

/**
 * Turns outbox snapshots into records for sends that just failed, got blocked, or
 * finished without some recipients. The first snapshot is the baseline (jobs from an
 * earlier launch are not reported again). Job ids are used for de-duplication only
 * and never leave the device. Not thread-safe: feed it from one collector.
 */
class OutboxTelemetry {
    private sealed interface Outcome {
        data class Blocked(val failure: FailureReason) : Outcome

        data class Failed(val failure: FailureReason) : Outcome

        data object SentWithSkipped : Outcome
    }

    private var seen: Map<String, Outcome>? = null

    fun records(items: List<OutboxItem>): List<TelemetryRecord> {
        val current = items.mapNotNull { item -> outcome(item)?.let { item.jobId to it } }.toMap()
        val previous = seen
        seen = current
        if (previous == null) return emptyList()
        return items.mapNotNull { item ->
            val outcome = current[item.jobId] ?: return@mapNotNull null
            if (previous[item.jobId] == outcome) null else record(outcome, item)
        }
    }

    private fun outcome(item: OutboxItem): Outcome? = when (val status = item.status) {
        is OutboxStatus.Blocked -> Outcome.Blocked(status.failure)
        is OutboxStatus.Failed -> Outcome.Failed(status.failure)
        OutboxStatus.Sent ->
            if (item.recipients.any { it.status == RecipientStatus.SKIPPED }) Outcome.SentWithSkipped else null
        is OutboxStatus.Sending -> null
    }

    private fun record(outcome: Outcome, item: OutboxItem): TelemetryRecord {
        val data = mutableMapOf(
            "media_kind" to if (item.mediaKind == MediaKind.PHOTO) "photo" else "video",
            "target" to if (item.groupId == null) "friends" else "group",
            "recipient_count" to item.recipientIds.size.toString(),
        )
        return when (outcome) {
            is Outcome.Blocked -> {
                data["failure"] = outcome.failure.code
                TelemetryRecord(
                    TelemetryRecord.Delivery.BREADCRUMB, TelemetryRecord.Level.WARNING, "send", "Send blocked", data,
                    listOf("send-blocked", outcome.failure.code),
                )
            }
            is Outcome.Failed -> {
                data["failure"] = outcome.failure.code
                // Device-side failures (or no stable reason) point at a bug worth a report.
                val unexpected = outcome.failure in setOf(
                    FailureReason.UNKNOWN,
                    FailureReason.STORAGE,
                    FailureReason.COMPRESSION,
                )
                TelemetryRecord(
                    if (unexpected) TelemetryRecord.Delivery.EVENT else TelemetryRecord.Delivery.BREADCRUMB,
                    TelemetryRecord.Level.ERROR, "send", "Send failed", data,
                    listOf("send-failed", outcome.failure.code),
                )
            }
            Outcome.SentWithSkipped -> {
                data["skipped_count"] = item.recipients.count { it.status == RecipientStatus.SKIPPED }.toString()
                TelemetryRecord(
                    TelemetryRecord.Delivery.BREADCRUMB, TelemetryRecord.Level.INFO, "send",
                    "Send skipped recipients", data, listOf("send-skipped"),
                )
            }
        }
    }
}
