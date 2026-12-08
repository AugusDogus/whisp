package whisp.chat.feature.safety

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import whisp.chat.core.CoreException
import whisp.chat.core.ReportReason
import whisp.chat.core.ReportRequest
import whisp.chat.data.UiError
import whisp.chat.testing.FakeCore
import whisp.chat.testing.MainDispatcherRule

class UserSafetyViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val core = FakeCore()
    private val riley = SafetyUser("u4", "Riley")

    @Test
    fun `blocking asks first, then blocks and confirms`() = runTest(main.dispatcher) {
        core.onBlockUser = {}
        val vm = UserSafetyViewModel(core)

        vm.requestBlock(riley)
        assertEquals(SafetyPrompt.ConfirmBlock(riley, working = false), vm.prompt.value)
        assertTrue(core.calls.isEmpty())

        vm.confirmBlock()
        advanceUntilIdle()

        assertEquals(listOf("blockUser:u4"), core.calls)
        assertNull(vm.prompt.value)
        assertEquals(SafetyMessage.Blocked("Riley"), vm.messages.first())
    }

    @Test
    fun `a report needs a reason and sends the trimmed details`() = runTest(main.dispatcher) {
        var sent: ReportRequest? = null
        core.onReportUser = { sent = it }
        val vm = UserSafetyViewModel(core)

        vm.requestReport(riley)
        vm.submitReport()
        advanceUntilIdle()
        assertNull(sent)

        vm.setReason(ReportReason.HARASSMENT)
        vm.setDetails("  keeps sending threats  ")
        vm.submitReport()
        advanceUntilIdle()

        assertEquals(ReportRequest("u4", ReportReason.HARASSMENT, "keeps sending threats"), sent)
        assertNull(vm.prompt.value)
        assertEquals(SafetyMessage.Reported, vm.messages.first())
    }

    @Test
    fun `a failed report keeps the form and shows why`() = runTest(main.dispatcher) {
        core.onReportUser = { throw CoreException.Network("offline") }
        val vm = UserSafetyViewModel(core)
        vm.requestReport(riley)
        vm.setReason(ReportReason.SPAM)
        vm.setDetails("links")

        vm.submitReport()
        advanceUntilIdle()

        val report = vm.prompt.value as SafetyPrompt.Report
        assertEquals(ReportProblem.Failed(UiError.Offline), report.problem)
        assertEquals("links", report.details)
        assertEquals(false, report.submitting)
    }

    @Test
    fun `details are capped at 2000 characters`() = runTest(main.dispatcher) {
        val vm = UserSafetyViewModel(core)
        vm.requestReport(riley)

        vm.setDetails("x".repeat(2_500))

        assertEquals(2_000, (vm.prompt.value as SafetyPrompt.Report).details.length)
    }

    @Test
    fun `the daily report limit gets its own message`() = runTest(main.dispatcher) {
        core.onReportUser = { throw CoreException.Server("report_user", 429u, "rate limited", null) }
        val vm = UserSafetyViewModel(core)
        vm.requestReport(riley)
        vm.setReason(ReportReason.SPAM)
        vm.submitReport()
        advanceUntilIdle()
        assertEquals(ReportProblem.DailyLimit, (vm.prompt.value as SafetyPrompt.Report).problem)
    }
}
