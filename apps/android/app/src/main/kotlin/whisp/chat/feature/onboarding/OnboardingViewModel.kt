package whisp.chat.feature.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import whisp.chat.core.SafetyStatus
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.data.UiError

/** A permission the app asks for during onboarding. */
enum class PermissionStep { Camera, Microphone, Notifications }

sealed interface OnboardingState {
    /** Asking for [step]; [index] of [count] permission steps still needed. */
    data class Permission(val step: PermissionStep, val index: Int, val count: Int) : OnboardingState

    data object CheckingPolicy : OnboardingState

    /** The content policy (Expo "Before you share"); skippable, sending asks again. */
    data class Policy(val saving: Boolean = false, val problem: PolicyProblem? = null) : OnboardingState

    data object Finished : OnboardingState
}

/** Why the policy step shows a problem. */
sealed interface PolicyProblem {
    /** Whether the account still has to accept couldn't be checked: check again, or accept later from Profile. */
    data class CheckFailed(val error: UiError) : PolicyProblem

    data class SaveFailed(val error: UiError) : PolicyProblem
}

/**
 * Mirrors Expo `onboarding.tsx` then `terms.tsx`: each missing permission in turn
 * (camera, microphone, notifications; only notifications can be skipped, but every
 * denial moves on), then the content policy when the account has not accepted it.
 */
class OnboardingViewModel(
    private val core: WhispCoreInterface,
    /** Permissions not granted yet, in order. */
    private val missing: List<PermissionStep>,
    private val onFinished: () -> Unit,
) : ViewModel() {
    private val _state = MutableStateFlow<OnboardingState>(OnboardingState.CheckingPolicy)
    val state: StateFlow<OnboardingState> = _state.asStateFlow()

    private var index = 0

    init {
        showStep()
    }

    /** The permission dialog for the current step closed (granted or not). */
    fun next() {
        if (_state.value !is OnboardingState.Permission) return
        index += 1
        showStep()
    }

    fun acceptPolicy() {
        val policy = _state.value as? OnboardingState.Policy ?: return
        if (policy.saving) return
        _state.value = OnboardingState.Policy(saving = true)
        viewModelScope.launch {
            when (val outcome = CoreOutcome.action("acceptContentPolicy") { core.acceptContentPolicy() }) {
                is CoreOutcome.Success -> finish()
                is CoreOutcome.Failure -> _state.value = OnboardingState.Policy(problem = PolicyProblem.SaveFailed(outcome.error))
            }
        }
    }

    /** "Try again" after the account check failed. */
    fun retryCheck() {
        val policy = _state.value as? OnboardingState.Policy ?: return
        if (policy.problem is PolicyProblem.CheckFailed) checkPolicy()
    }

    /** "Not now": the send flow asks again before the first send. */
    fun skipPolicy() {
        val policy = _state.value as? OnboardingState.Policy ?: return
        if (!policy.saving) finish()
    }

    private fun showStep() {
        if (index < missing.size) {
            _state.value = OnboardingState.Permission(missing[index], index, missing.size)
            return
        }
        checkPolicy()
    }

    private fun checkPolicy() {
        _state.value = OnboardingState.CheckingPolicy
        viewModelScope.launch {
            when (val outcome = CoreOutcome.of("safetyStatus") { core.safetyStatus() }) {
                is CoreOutcome.Success -> when (outcome.value) {
                    is SafetyStatus.AcceptanceRequired -> _state.value = OnboardingState.Policy()
                    SafetyStatus.Allowed, SafetyStatus.Suspended, SafetyStatus.Unavailable -> finish()
                }
                // Expo shows the policy with the error and lets the user continue.
                is CoreOutcome.Failure -> _state.value = OnboardingState.Policy(problem = PolicyProblem.CheckFailed(outcome.error))
            }
        }
    }

    private fun finish() {
        _state.value = OnboardingState.Finished
        onFinished()
    }
}
