package whisp.chat.feature.send

import whisp.chat.observability.Observability
import kotlinx.coroutines.delay
import whisp.chat.core.CoreException
import whisp.chat.core.SendInterruption
import whisp.chat.core.SendStep
import whisp.chat.core.WhispCoreInterface
import java.io.IOException

/** How a worker run ended, which decides the WorkManager result. */
enum class SendRunResult {
    /** Sent or permanently failed; the outbox shows it. */
    Finished,

    /** Transient: let WorkManager retry with backoff. */
    RetryLater,

    /** Blocked on the user (retry button) or on storage; no automatic retry. */
    WaitForUser,

    /** No usable session; the next sign-in or foreground reschedules it. */
    WaitForSignIn,
}

/**
 * The contract's worker loop: ask Rust for the next step, perform the native part
 * (compression, the HTTP transfer), and repeat. Rust checkpoints before returning
 * every step, so stopping anywhere is safe and the next run resumes.
 */
class SendLoop(
    private val core: WhispCoreInterface,
    private val compressor: MediaCompressor,
    private val transfers: TransferClient,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    suspend fun run(jobId: String): SendRunResult = try {
        loop(jobId)
    } catch (e: CoreException) {
        handle(jobId, e)
    }

    private suspend fun loop(jobId: String): SendRunResult {
        var confirmations = 0
        while (true) {
            when (val step = core.advanceSend(jobId)) {
                is SendStep.Compress -> try {
                    compressor.compress(step.mediaKind, step.sourcePath, step.outputPath)
                } catch (e: IOException) {
                    return outcome(core.reportSendInterruption(jobId, SendInterruption.COMPRESSION))
                }
                is SendStep.Upload -> {
                    val outcome = transfers.upload(step.transfer)
                    core.recordTransferResult(step.transfer.tag, outcome)
                }
                SendStep.AwaitDeliveryConfirmation -> {
                    // Upload callbacks can lag the transfer slightly: recheck at
                    // 250, 500, 1000 ms, then hand the job back to OS backoff.
                    if (confirmations == MAX_CONFIRMATION_CHECKS) return SendRunResult.RetryLater
                    sleep(250L shl confirmations)
                    confirmations += 1
                }
                SendStep.Continue -> Unit
                is SendStep.RetryLater, is SendStep.Blocked, SendStep.Sent, is SendStep.Failed ->
                    return outcome(step)
            }
        }
    }

    private suspend fun handle(jobId: String, error: CoreException): SendRunResult = when (error) {
        is CoreException.ProtectedDataUnavailable, is CoreException.Network -> SendRunResult.RetryLater
        is CoreException.NotSignedIn, is CoreException.Unauthorized -> SendRunResult.WaitForSignIn
        else -> try {
            // A step failed in an unexpected way: the job pauses on storage; keep the cause.
            Observability.record(error, "send job")
            outcome(core.reportSendInterruption(jobId, SendInterruption.STORAGE))
        } catch (e: CoreException) {
            Observability.record(e, "report send interruption")
            SendRunResult.WaitForUser
        }
    }

    private fun outcome(step: SendStep): SendRunResult = when (step) {
        is SendStep.RetryLater -> SendRunResult.RetryLater
        is SendStep.Blocked -> SendRunResult.WaitForUser
        SendStep.Sent, is SendStep.Failed -> SendRunResult.Finished
        // Rust only answers an interruption with a terminal or paused step; treat
        // anything else as "run again later" rather than spinning here.
        is SendStep.Compress, is SendStep.Upload, SendStep.AwaitDeliveryConfirmation, SendStep.Continue ->
            SendRunResult.RetryLater
    }

    private companion object {
        const val MAX_CONFIRMATION_CHECKS = 3
    }
}
