package whisp.chat.data

import whisp.chat.observability.Observability
import whisp.chat.core.CoreException

/** Result of one core call as a value: callers must handle [Failure]. */
sealed interface CoreOutcome<out T> {
    data class Success<out T>(val value: T) : CoreOutcome<T>

    data class Failure(val error: UiError) : CoreOutcome<Nothing>

    companion object {
        /** Refreshes keep connectivity failures as breadcrumbs. */
        suspend fun <T> of(name: String, block: suspend () -> T): CoreOutcome<T> =
            run(block) { Observability.record(it, name) }

        /** A direct action failed visibly, even if the cause is a temporary outage. */
        suspend fun <T> action(name: String, block: suspend () -> T): CoreOutcome<T> =
            run(block) { Observability.actionFailed(it, name) }

        // Cancellation and non-core exceptions propagate unchanged.
        private suspend fun <T> run(block: suspend () -> T, report: (CoreException) -> Unit): CoreOutcome<T> = try {
            Success(block())
        } catch (e: CoreException) {
            report(e)
            Failure(UiError.from(e))
        }
    }
}
