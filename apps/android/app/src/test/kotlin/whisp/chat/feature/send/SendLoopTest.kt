package whisp.chat.feature.send

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import whisp.chat.core.CoreException
import whisp.chat.core.HttpHeader
import whisp.chat.core.MediaKind
import whisp.chat.core.SendInterruption
import whisp.chat.core.SendStep
import whisp.chat.core.TransferOutcome
import whisp.chat.core.UploadTransfer
import whisp.chat.testing.FakeCore
import java.io.IOException

class SendLoopTest {
    private val core = FakeCore()
    private val compressed = mutableListOf<String>()
    private val sleeps = mutableListOf<Long>()
    private var compressor = MediaCompressor { _, _, output -> compressed += output }
    private var transfers = TransferClient { TransferOutcome.Completed(201u) }

    private fun loop() = SendLoop(core, compressor, transfers, sleep = { sleeps += it })

    private val transfer = UploadTransfer(
        tag = "device.job",
        jobId = "job",
        method = "PUT",
        url = "https://upload.invalid/presigned",
        headers = listOf(HttpHeader("x-uploadthing-version", "7.7.4")),
        bodyPath = "/data/job/multipart",
    )

    private fun script(vararg steps: SendStep) {
        core.steps = ArrayDeque(steps.map { step -> { step } })
    }

    @Test
    fun `runs compress, upload, confirmation and finishes when sent`() = runTest {
        script(
            SendStep.Compress(MediaKind.PHOTO, "/in.jpg", "/out.jpg"),
            SendStep.Continue,
            SendStep.Upload(transfer),
            SendStep.AwaitDeliveryConfirmation,
            SendStep.Sent,
        )

        val result = loop().run("job")

        assertEquals(SendRunResult.Finished, result)
        assertEquals(listOf("/out.jpg"), compressed)
        assertEquals(listOf("device.job" to TransferOutcome.Completed(201u)), core.transferResults)
        assertEquals(listOf(250L), sleeps)
    }

    @Test
    fun `records a transport error instead of throwing`() = runTest {
        transfers = TransferClient { TransferOutcome.TransportError }
        script(SendStep.Upload(transfer), SendStep.RetryLater("upload failed"))

        assertEquals(SendRunResult.RetryLater, loop().run("job"))
        assertEquals(listOf("device.job" to TransferOutcome.TransportError), core.transferResults)
    }

    @Test
    fun `hands pending confirmation back to the OS after three backoffs`() = runTest {
        script(*Array(4) { SendStep.AwaitDeliveryConfirmation })

        assertEquals(SendRunResult.RetryLater, loop().run("job"))
        assertEquals(listOf(250L, 500L, 1_000L), sleeps)
    }

    @Test
    fun `reports a compression failure and follows Rust's answer`() = runTest {
        compressor = MediaCompressor { _, _, _ -> throw IOException("decode failed") }
        script(SendStep.Compress(MediaKind.PHOTO, "/in.jpg", "/out.jpg"))
        core.onReportInterruption = { _, _ -> SendStep.Blocked("compression") }

        assertEquals(SendRunResult.WaitForUser, loop().run("job"))
        assertEquals("reportSendInterruption:${SendInterruption.COMPRESSION}", core.calls.last())
    }

    @Test
    fun `locked keystore and network errors reschedule`() = runTest {
        core.steps = ArrayDeque(listOf({ throw CoreException.ProtectedDataUnavailable() }))
        assertEquals(SendRunResult.RetryLater, loop().run("job"))

        core.steps = ArrayDeque(listOf({ throw CoreException.Network("offline") }))
        assertEquals(SendRunResult.RetryLater, loop().run("job"))
    }

    @Test
    fun `signed out stops without touching the job`() = runTest {
        core.steps = ArrayDeque(listOf({ throw CoreException.NotSignedIn() }))

        assertEquals(SendRunResult.WaitForSignIn, loop().run("job"))
        assertEquals(listOf("advanceSend"), core.calls)
    }

    @Test
    fun `any other core error reports a storage interruption`() = runTest {
        core.steps = ArrayDeque(listOf({ throw CoreException.Storage("advance_send", "disk full") }))
        core.onReportInterruption = { _, _ -> SendStep.RetryLater("storage") }

        assertEquals(SendRunResult.RetryLater, loop().run("job"))
        assertEquals("reportSendInterruption:${SendInterruption.STORAGE}", core.calls.last())
    }

    @Test
    fun `terminal failures finish the run`() = runTest {
        script(SendStep.Failed("expired"))
        assertEquals(SendRunResult.Finished, loop().run("job"))
    }
}
