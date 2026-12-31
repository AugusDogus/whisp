package whisp.chat.data

import android.content.res.Resources
import android.icu.text.ListFormatter
import whisp.chat.R
import whisp.chat.core.FailureReason

/**
 * Short, plain wording for failures people see, like Expo's `failure-copy.ts`.
 * Server and send-job messages are diagnostic: they are logged, never shown, and
 * only the stable [FailureReason] picks the copy.
 */
object FailureCopy {
    /** Fixed wording for [reason]; null for [FailureReason.UNKNOWN], which has none. */
    fun reason(resources: Resources, reason: FailureReason): String? = when (reason) {
        FailureReason.OFFLINE -> resources.getString(R.string.failure_offline)
        FailureReason.SIGNED_OUT -> resources.getString(R.string.failure_signed_out)
        FailureReason.SHARING_RESTRICTED -> resources.getString(R.string.failure_sharing_restricted)
        FailureReason.DEVICE_UNAVAILABLE -> resources.getString(R.string.failure_device_unavailable)
        FailureReason.UPDATE_REQUIRED -> resources.getString(R.string.failure_update_required)
        FailureReason.RECIPIENT_UPDATE_REQUIRED -> needsUpdate(resources, emptyList())
        FailureReason.RECIPIENTS_CHANGED -> resources.getString(R.string.failure_recipients_changed)
        FailureReason.EXPIRED -> resources.getString(R.string.failure_expired)
        FailureReason.ALREADY_VIEWED -> resources.getString(R.string.failure_already_viewed)
        FailureReason.SENT_BEFORE_DEVICE -> resources.getString(R.string.failure_sent_before_device)
        FailureReason.NOT_DELIVERED -> resources.getString(R.string.failure_not_delivered)
        FailureReason.REJECTED -> resources.getString(R.string.failure_rejected)
        FailureReason.SERVER_UNAVAILABLE -> resources.getString(R.string.failure_server_unavailable)
        FailureReason.COMPRESSION -> resources.getString(R.string.failure_compression)
        FailureReason.STORAGE -> resources.getString(R.string.failure_storage)
        FailureReason.UNKNOWN -> null
    }

    /** Friends who must update whisp to get whisps. Empty [names] when not every name is known. */
    fun needsUpdate(resources: Resources, names: List<String>): String {
        if (names.isEmpty()) return resources.getString(R.string.failure_needs_update_someone)
        val list = ListFormatter.getInstance(resources.configuration.locales[0]).format(names)
        return resources.getQuantityString(R.plurals.failure_needs_update, names.size, list)
    }

    /** A paused ([paused]) or failed send. [names] as for [needsUpdate]. */
    fun send(resources: Resources, failure: FailureReason, paused: Boolean, names: List<String> = emptyList()): String =
        if (failure == FailureReason.RECIPIENT_UPDATE_REQUIRED) {
            needsUpdate(resources, names)
        } else {
            reason(resources, failure)
                ?: resources.getString(if (paused) R.string.failure_send_paused else R.string.failure_send_failed)
        }

    /** Every name for [ids], or none when any is unknown (copy never names only some). */
    fun knownNames(ids: List<String>, nameOf: (String) -> String?): List<String> {
        val names = ids.mapNotNull(nameOf)
        return if (names.size == ids.size) names else emptyList()
    }
}
