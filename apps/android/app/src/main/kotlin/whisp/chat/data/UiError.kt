package whisp.chat.data

import androidx.compose.runtime.Composable
import android.content.Context
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import whisp.chat.R
import whisp.chat.core.CoreException

/**
 * What a screen tells the user about a failed core call. Built from [CoreException]
 * cases, never from message text.
 */
sealed interface UiError {
    /** The contract method exists but the Rust side has not landed yet. */
    data object NotAvailableYet : UiError

    data object Offline : UiError

    data object SignedOut : UiError

    data object DeviceLocked : UiError

    data object Gone : UiError

    /** Anything else: [detail] is the core's user-presentable Display text. */
    data class Problem(val detail: String) : UiError

    /** Whether trying the same action again can help. */
    val retryable: Boolean
        get() = when (this) {
            Offline, DeviceLocked, is Problem -> true
            NotAvailableYet, SignedOut, Gone -> false
        }

    companion object {
        fun from(error: Throwable): UiError = when (error) {
            is CoreException.NotImplemented -> NotAvailableYet
            is CoreException.Network -> Offline
            is CoreException.NotSignedIn, is CoreException.Unauthorized -> SignedOut
            is CoreException.ProtectedDataUnavailable -> DeviceLocked
            is CoreException.NotFound -> Gone
            // CoreException.toString() is the Rust Display text: safe to show.
            is CoreException -> Problem(error.toString())
            else -> Problem(error.message ?: error.javaClass.simpleName)
        }
    }
}

fun UiError.message(context: Context): String = when (this) {
    UiError.NotAvailableYet -> context.getString(R.string.error_not_available)
    UiError.Offline -> context.getString(R.string.error_offline)
    UiError.SignedOut -> context.getString(R.string.error_signed_out)
    UiError.DeviceLocked -> context.getString(R.string.error_locked)
    UiError.Gone -> context.getString(R.string.error_gone)
    is UiError.Problem -> detail
}

@Composable
fun UiError.message(): String {
    LocalConfiguration.current // Re-read strings when the locale changes.
    return message(LocalContext.current)
}
