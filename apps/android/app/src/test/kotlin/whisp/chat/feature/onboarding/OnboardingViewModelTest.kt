package whisp.chat.feature.onboarding

import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import whisp.chat.core.SafetyStatus
import whisp.chat.testing.FakeCore
import whisp.chat.testing.MainDispatcherRule

class OnboardingViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val core = FakeCore()
    private var finished = 0

    @Test
    fun `asks each missing permission, then the policy, then finishes`() = runTest(main.dispatcher) {
        core.onSafetyStatus = { SafetyStatus.AcceptanceRequired("v") }
        core.onAcceptContentPolicy = {}
        val vm = OnboardingViewModel(core, listOf(PermissionStep.Camera, PermissionStep.Notifications)) { finished += 1 }

        assertEquals(OnboardingState.Permission(PermissionStep.Camera, 0, 2), vm.state.value)
        vm.next()
        assertEquals(OnboardingState.Permission(PermissionStep.Notifications, 1, 2), vm.state.value)
        vm.next()
        advanceUntilIdle()
        assertEquals(OnboardingState.Policy(), vm.state.value)

        vm.acceptPolicy()
        advanceUntilIdle()

        assertTrue("acceptContentPolicy" in core.calls)
        assertEquals(OnboardingState.Finished, vm.state.value)
        assertEquals(1, finished)
    }

    @Test
    fun `an account that already accepted skips the policy`() = runTest(main.dispatcher) {
        core.onSafetyStatus = { SafetyStatus.Allowed }
        val vm = OnboardingViewModel(core, emptyList()) { finished += 1 }
        advanceUntilIdle()

        assertEquals(OnboardingState.Finished, vm.state.value)
        assertEquals(1, finished)
    }

    @Test
    fun `the policy can be put off`() = runTest(main.dispatcher) {
        core.onSafetyStatus = { SafetyStatus.AcceptanceRequired("v") }
        val vm = OnboardingViewModel(core, emptyList()) { finished += 1 }
        advanceUntilIdle()

        vm.skipPolicy()

        assertEquals(OnboardingState.Finished, vm.state.value)
        assertTrue(core.calls.none { it == "acceptContentPolicy" })
    }

    @Test
    fun `a failed account check says so and can check again`() = runTest(main.dispatcher) {
        var fail = true
        val core = whisp.chat.testing.FakeCore().apply {
            onSafetyStatus = { if (fail) throw whisp.chat.core.CoreException.Network("offline") else whisp.chat.core.SafetyStatus.AcceptanceRequired("v1") }
        }
        val vm = OnboardingViewModel(core, emptyList()) {}
        advanceUntilIdle()
        org.junit.Assert.assertEquals(
            OnboardingState.Policy(problem = PolicyProblem.CheckFailed(whisp.chat.data.UiError.Offline)),
            vm.state.value,
        )

        fail = false
        vm.retryCheck()
        advanceUntilIdle()
        org.junit.Assert.assertEquals(OnboardingState.Policy(), vm.state.value)
    }
}
