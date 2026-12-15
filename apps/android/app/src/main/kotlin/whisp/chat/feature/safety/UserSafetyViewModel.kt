package whisp.chat.feature.safety

import whisp.chat.observability.Observability
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import whisp.chat.core.CoreException
import whisp.chat.core.ReportReason
import whisp.chat.core.ReportRequest
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.data.UiError

/** Someone the user can block or report. */
data class SafetyUser(val id: String, val name: String)

/** The dialog or sheet currently open, if any. */
sealed interface SafetyPrompt {
    data class ConfirmBlock(val user: SafetyUser, val working: Boolean, val error: UiError? = null) : SafetyPrompt

    data class Report(
        val user: SafetyUser,
        val reason: ReportReason? = null,
        val details: String = "",
        val submitting: Boolean = false,
        val problem: ReportProblem? = null,
    ) : SafetyPrompt
}

/** Why a report did not go through. */
sealed interface ReportProblem {
    /** The server's limit of reports per day (HTTP 429). */
    data object DailyLimit : ReportProblem

    data class Failed(val error: UiError) : ReportProblem
}

sealed interface SafetyMessage {
    data class Blocked(val name: String) : SafetyMessage

    data object Reported : SafetyMessage
}

/**
 * Block and report, mirroring Expo `safety-actions.tsx`. Blocking removes the
 * friendship and drops the user's whisps, requests, and row from every local
 * snapshot (whisp-core does that); the screens update from their listeners.
 */
class UserSafetyViewModel(private val core: WhispCoreInterface) : ViewModel() {
    private val _prompt = MutableStateFlow<SafetyPrompt?>(null)
    val prompt: StateFlow<SafetyPrompt?> = _prompt.asStateFlow()

    private val _messages = Channel<SafetyMessage>(Channel.BUFFERED)
    val messages: Flow<SafetyMessage> = _messages.receiveAsFlow()

    fun requestBlock(user: SafetyUser) {
        _prompt.value = SafetyPrompt.ConfirmBlock(user, working = false)
    }

    fun confirmBlock() {
        val prompt = _prompt.value as? SafetyPrompt.ConfirmBlock ?: return
        if (prompt.working) return
        _prompt.value = prompt.copy(working = true, error = null)
        viewModelScope.launch {
            when (val outcome = CoreOutcome.action("blockUser") { core.blockUser(prompt.user.id) }) {
                is CoreOutcome.Success -> {
                    _prompt.value = null
                    _messages.send(SafetyMessage.Blocked(prompt.user.name))
                }
                is CoreOutcome.Failure -> _prompt.value = prompt.copy(working = false, error = outcome.error)
            }
        }
    }

    fun requestReport(user: SafetyUser) {
        _prompt.value = SafetyPrompt.Report(user)
    }

    fun setReason(reason: ReportReason) = updateReport { it.copy(reason = reason, problem = null) }

    fun setDetails(details: String) = updateReport { it.copy(details = details.take(MAX_DETAILS)) }

    fun submitReport() {
        val report = _prompt.value as? SafetyPrompt.Report ?: return
        val reason = report.reason ?: return
        if (report.submitting) return
        _prompt.value = report.copy(submitting = true, problem = null)
        viewModelScope.launch {
            val request = ReportRequest(report.user.id, reason, report.details.trim())
            val problem = try {
                core.reportUser(request)
                null
            } catch (e: CoreException.Server) {
                Observability.actionFailed(e, "report user")
                if (e.status.toInt() == 429) ReportProblem.DailyLimit else ReportProblem.Failed(UiError.from(e))
            } catch (e: CoreException) {
                Observability.actionFailed(e, "report user")
                ReportProblem.Failed(UiError.from(e))
            }
            if (problem == null) {
                _prompt.value = null
                _messages.send(SafetyMessage.Reported)
            } else {
                updateReport { it.copy(submitting = false, problem = problem) }
            }
        }
    }

    fun dismiss() {
        val prompt = _prompt.value
        val busy = (prompt as? SafetyPrompt.ConfirmBlock)?.working == true || (prompt as? SafetyPrompt.Report)?.submitting == true
        if (!busy) _prompt.value = null
    }

    private fun updateReport(transform: (SafetyPrompt.Report) -> SafetyPrompt.Report) {
        _prompt.update { if (it is SafetyPrompt.Report) transform(it) else it }
    }

    private companion object {
        const val MAX_DETAILS = 2_000
    }
}
