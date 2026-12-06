package whisp.chat.data

import whisp.chat.core.CoreException

/** Result of one core call as a value: callers must handle [Failure]. */
sealed interface CoreOutcome<out T> {
    data class Success<out T>(val value: T) : CoreOutcome<T>

    data class Failure(val error: UiError) : CoreOutcome<Nothing>

    companion object {
        /**
         * Runs [block], turning a [CoreException] into [Failure]. Cancellation and
         * non-core exceptions (bugs) propagate unchanged.
         */
        suspend fun <T> of(block: suspend () -> T): CoreOutcome<T> = try {
            Success(block())
        } catch (e: CoreException) {
            Failure(UiError.from(e))
        }
    }
}
