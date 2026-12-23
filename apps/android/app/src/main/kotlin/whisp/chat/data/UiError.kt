package whisp.chat.data

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import whisp.chat.R
import whisp.chat.core.CoreException
import whisp.chat.core.FailureReason

/**
 * What a screen tells the user about a failed core call. Built from [CoreException]
 * cases, never from message text.
 */
sealed interface UiError {
    /** The contract method exists but the Rust side has not landed yet. */
    data object NotAvailableYet : UiError

    data object InboxUnavailable : UiError

    data object Offline : UiError

    data object SignedOut : UiError

    data object DeviceLocked : UiError

    data object Gone : UiError

    /**
     * The import from the Expo app is still pending for this account, so whisp-core
     * refuses to set up encryption (docs/native/migration.md, "An unfinished import").
     * Restarting whisp runs the import again; retrying now cannot help.
     */
    data object FinishingUpdate : UiError

    /** An older inviter omitted the tree. Retrying the same invitation cannot repair it. */
    data object IncompleteInvitation : UiError

    /** The server refused with a stable reason; worded by [FailureCopy], never [CoreException] text. */
    data class Failure(val reason: FailureReason) : UiError

    /** Anything else: [detail] is the core's user-presentable Display text. */
    data class Problem(val detail: String) : UiError

    /** Whether trying the same action again can help. */
    val retryable: Boolean
        get() = when (this) {
            InboxUnavailable, Offline, DeviceLocked, is Problem -> true
            NotAvailableYet, SignedOut, Gone, FinishingUpdate, IncompleteInvitation -> false
            is Failure -> reason in RETRYABLE
        }

    companion object {
        /**
         * whisp-core's only [CoreException.ProtocolFailure] for this operation (migration.rs
         * `ensure_not_awaiting_import`): an expected state shown as [FinishingUpdate].
         */
        const val PENDING_IMPORT_OPERATION = "encryption setup"

        private val RETRYABLE = setOf(
            FailureReason.OFFLINE,
            FailureReason.SERVER_UNAVAILABLE,
            FailureReason.DEVICE_UNAVAILABLE,
            FailureReason.RECIPIENTS_CHANGED,
            FailureReason.STORAGE,
        )

        fun from(error: Throwable): UiError = when (error) {
            is CoreException.NotImplemented -> NotAvailableYet
            is CoreException.Network -> Offline
            is CoreException.NotSignedIn, is CoreException.Unauthorized -> SignedOut
            is CoreException.ProtectedDataUnavailable -> DeviceLocked
            is CoreException.NotFound -> Gone
            is CoreException.ProtocolFailure if error.operation == PENDING_IMPORT_OPERATION -> FinishingUpdate
            is CoreException.ProtocolFailure if error.operation == "missing Welcome tree" -> IncompleteInvitation
            is CoreException.Server -> {
                val reason = error.failure?.takeUnless { it == FailureReason.UNKNOWN }
                when {
                    error.status.toInt() in 500..599 && (reason == null || reason == FailureReason.SERVER_UNAVAILABLE) &&
                        error.operation in setOf("messages.inbox", "groups.inbox", "friends.list") -> InboxUnavailable
                    reason != null -> Failure(reason)
                    else -> Problem(error.reason)
                }
            }
            // CoreException.toString() is the Rust Display text: safe to show.
            is CoreException -> Problem(error.toString())
            else -> Problem(error.message ?: error.javaClass.simpleName)
        }
    }
}

fun UiError.message(resources: Resources): String = when (this) {
    UiError.NotAvailableYet -> resources.getString(R.string.error_not_available)
    UiError.InboxUnavailable -> resources.getString(R.string.error_inbox)
    UiError.Offline -> resources.getString(R.string.error_offline)
    UiError.SignedOut -> resources.getString(R.string.error_signed_out)
    UiError.DeviceLocked -> resources.getString(R.string.error_locked)
    UiError.Gone -> resources.getString(R.string.error_gone)
    UiError.FinishingUpdate -> resources.getString(R.string.error_finishing_update)
    UiError.IncompleteInvitation -> resources.getString(R.string.failure_incomplete_invitation)
    // from() never builds Failure(UNKNOWN), the one reason without copy.
    is UiError.Failure -> FailureCopy.reason(resources, reason) ?: resources.getString(R.string.failure_send_failed)
    is UiError.Problem -> detail
}

/** A short title naming what went wrong, for cards that show a title over [message]. */
fun UiError.title(resources: Resources): String = resources.getString(
    when (this) {
        UiError.NotAvailableYet -> R.string.error_title_not_available
        UiError.InboxUnavailable -> R.string.error_title_inbox
        UiError.Offline -> R.string.error_title_offline
        UiError.SignedOut -> R.string.error_title_signed_out
        UiError.DeviceLocked -> R.string.error_title_locked
        UiError.Gone -> R.string.error_title_gone
        UiError.FinishingUpdate -> R.string.migration_restart_title
        UiError.IncompleteInvitation, is UiError.Failure, is UiError.Problem -> R.string.error_title_problem
    },
)

@Composable
fun UiError.title(): String = title(LocalResources.current)

/** Configuration-aware: re-read when the locale changes. */
@Composable
fun UiError.message(): String = message(LocalResources.current)
