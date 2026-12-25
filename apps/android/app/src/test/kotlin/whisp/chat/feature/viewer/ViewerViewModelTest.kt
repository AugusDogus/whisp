package whisp.chat.feature.viewer

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import androidx.test.ext.junit.runners.AndroidJUnit4
import whisp.chat.core.CoreException
import whisp.chat.core.FailureReason
import whisp.chat.core.MediaKind
import whisp.chat.core.OpenedWhisp
import whisp.chat.data.UiError
import whisp.chat.observability.TelemetryRecord
import whisp.chat.testing.FakeCore
import whisp.chat.testing.MainDispatcherRule
import whisp.chat.testing.TelemetryRule

// Robolectric: the acknowledge and release failure paths log through android.util.Log.
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ViewerViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    @get:Rule
    val telemetry = TelemetryRule()

    private val core = FakeCore().apply {
        onOpenWhisp = { id -> OpenedWhisp(id, "m-$id", "u1", MediaKind.PHOTO, "/$id.jpg") }
        onAcknowledge = {}
        onRelease = {}
    }

    private fun TestScope.viewModel(vararg ids: String) =
        ViewerViewModel(core, ids.toList(), applicationScope = this)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `only claimed deliveries dismiss their notifications even when the next one opens ahead`() = runTest(main.dispatcher) {
        val viewed = mutableListOf<String>()
        val vm = ViewerViewModel(core, listOf("d1", "d2"), this) { viewed += it }
        advanceUntilIdle()
        vm.onDisplayed("d1")
        advanceUntilIdle()
        assertEquals("d2", vm.upNext.value?.deliveryId)
        assertEquals(listOf("d1"), viewed)
        core.onConfirmUnviewed = { throw CoreException.Network("offline") }
        vm.next()
        advanceUntilIdle()
        assertEquals(listOf("d1"), viewed)
    }

    @Test
    fun `a whisp that fails to open is recorded without its diagnostic text or ids`() = runTest(main.dispatcher) {
        // (A ProtocolFailure's text comes from the native core, which JVM tests cannot load.)
        core.onOpenWhisp = { id ->
            throw CoreException.Server("mls.open", 409u, "delivery $id: bad ciphertext from u1", FailureReason.REJECTED)
        }
        val vm = viewModel("d1")
        advanceUntilIdle()

        assertEquals(true, vm.state.value is ViewerUiState.Failed)
        val record = telemetry.records.single()
        assertEquals("open whisp", record.data["action"])
        assertEquals("mls.open", record.data["operation"])
        assertEquals("CoreError.Server", record.message)
        assertEquals(false, record.toString().contains("d1") || record.toString().contains("ciphertext"))
    }

    @Test
    fun `visible download failures produce one standalone event without the signed URL`() = runTest(main.dispatcher) {
        core.onOpenWhisp = {
            throw CoreException.Server("media download", 503u, "https://example.org/private", FailureReason.SERVER_UNAVAILABLE)
        }
        viewModel("d1")
        advanceUntilIdle()

        val record = telemetry.records.single()
        assertEquals(TelemetryRecord.Delivery.EVENT, record.delivery)
        assertEquals("download", record.data["stage"])
        assertEquals("503", record.data["status"])
        assertEquals(false, record.toString().contains("example.org"))
    }

    @Test
    fun `unreadable media reports only the active first frame failure`() = runTest(main.dispatcher) {
        val vm = viewModel("d1")
        runCurrent()
        vm.onUnreadable("stale")
        vm.onUnreadable("d1")
        vm.onUnreadable("d1")
        assertEquals("photo_decode", telemetry.records.single().data["stage"])
    }

    @Test
    fun `a slow claim is visible without consuming the whisp or reporting a late frame`() = runTest(main.dispatcher) {
        val gate = CompletableDeferred<Unit>()
        core.onConfirmUnviewed = { gate.await() }
        val vm = viewModel("d1")
        runCurrent()
        vm.reportSlowViewer()
        assertEquals("claim", telemetry.records.single().data["stage"])
        assertEquals(TelemetryRecord.Level.WARNING, telemetry.records.single().level)
        assertEquals(true, vm.state.value is ViewerUiState.Opening)
        gate.complete(Unit)
        runCurrent()
        vm.onDrawn("d1")
        vm.reportSlowViewer()
        vm.close()
        vm.reportSlowViewer()
        assertEquals(1, telemetry.records.size)
    }

    @Test
    fun `failed acknowledgments and releases are recorded`() = runTest(main.dispatcher) {
        core.onAcknowledge = { throw CoreException.Network("offline") }
        core.onRelease = { throw CoreException.Storage("plaintext removal", "busy") }
        val vm = viewModel("d1")
        advanceUntilIdle()

        vm.onDisplayed("d1")
        vm.close()
        advanceUntilIdle()

        assertEquals(listOf("acknowledge whisp", "release whisp"), telemetry.actions)
    }

    @Test
    fun `losing the first claim never shows the downloaded file`() = runTest(main.dispatcher) {
        val gate = CompletableDeferred<Unit>()
        core.onConfirmUnviewed = {
            gate.await()
            throw CoreException.Server("Opening this whisp", 412u, "viewed", FailureReason.ALREADY_VIEWED)
        }
        val vm = viewModel("d1")
        advanceUntilIdle()
        assertEquals(ViewerUiState.Opening(ViewerPosition(0, 1)), vm.state.value)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(UiError.Failure(FailureReason.ALREADY_VIEWED), (vm.state.value as ViewerUiState.Failed).error)
        assertEquals(TelemetryRecord.Delivery.BREADCRUMB, telemetry.records.single().delivery)
        assertEquals(listOf("openWhisp:d1", "confirmUnviewed:d1"), core.calls)
    }

    @Test
    fun `an extra tap while claiming cannot skip a whisp before it appears`() = runTest(main.dispatcher) {
        val gate = CompletableDeferred<Unit>()
        core.onConfirmUnviewed = { gate.await() }
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()
        vm.next()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals("d1", (vm.state.value as ViewerUiState.Showing).whisp.deliveryId)
        assertEquals(listOf("openWhisp:d1", "confirmUnviewed:d1"), core.calls)
    }

    @Test
    fun `opens the first whisp and acknowledges it only once displayed`() = runTest(main.dispatcher) {
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()

        val showing = vm.state.value as ViewerUiState.Showing
        assertEquals("d1", showing.whisp.deliveryId)
        assertEquals(ViewerPosition(index = 0, count = 2), showing.position)
        assertEquals(0, core.calls.count { it.startsWith("acknowledgeViewed") })

        vm.onDisplayed("d1")
        vm.onDisplayed("d1")
        advanceUntilIdle()
        assertEquals(listOf("acknowledgeViewed:d1"), core.calls.filter { it.startsWith("acknowledgeViewed") })
    }

    @Test
    fun `advancing releases the current whisp and opens the next`() = runTest(main.dispatcher) {
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()
        vm.onDisplayed("d1")

        vm.next()
        advanceUntilIdle()

        val showing = vm.state.value as ViewerUiState.Showing
        assertEquals("d2", showing.whisp.deliveryId)
        assertEquals(1, showing.position.index)
        assertEquals(listOf("openWhisp:d1", "confirmUnviewed:d1", "acknowledgeViewed:d1", "releaseWhisp:d1", "openWhisp:d2", "confirmUnviewed:d2"), core.calls)
    }

    @Test
    fun `the next whisp is decrypted ahead once the current one is acknowledged, and not acknowledged itself`() =
        runTest(main.dispatcher) {
            val vm = viewModel("d1", "d2", "d3")
            advanceUntilIdle()
            assertEquals(null, vm.upNext.value)

            vm.onDisplayed("d1")
            advanceUntilIdle()

            assertEquals("d2", vm.upNext.value?.deliveryId)
            // Never two core calls at once: the next opens after the acknowledgement.
            assertEquals(listOf("openWhisp:d1", "confirmUnviewed:d1", "acknowledgeViewed:d1", "openWhisp:d2"), core.calls)
        }

    @Test
    fun `a tap shows the whisp decrypted ahead once the server confirms it is unviewed`() = runTest(main.dispatcher) {
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()
        vm.onDisplayed("d1")
        advanceUntilIdle()

        vm.next()
        advanceUntilIdle()

        // No second download, only the exclusive claim ran since the tap.
        assertEquals("d2", (vm.state.value as ViewerUiState.Showing).whisp.deliveryId)
        assertEquals(null, vm.upNext.value)
        assertEquals(1, core.calls.count { it == "openWhisp:d2" })
        assertEquals(true, "confirmUnviewed:d2" in core.calls)
    }

    @Test
    fun `failed playback retries only the same claimed file`() =
        runTest(main.dispatcher) {
            val vm = viewModel("d1")
            advanceUntilIdle()

            vm.onUnreadable("d1")

            assertEquals(ViewerUiState.Unreadable(MediaKind.PHOTO, ViewerPosition(0, 1)), vm.state.value)
            vm.retry()
            advanceUntilIdle()
            assertEquals("d1", (vm.state.value as ViewerUiState.Showing).whisp.deliveryId)
            assertEquals(
                listOf("openWhisp:d1", "confirmUnviewed:d1"),
                core.calls.filter { it.endsWith(":d1") },
            )
            assertEquals(false, "acknowledgeViewed:d1" in core.calls)
        }

    @Test
    fun `a decode error after the whisp was drawn does not take it back`() = runTest(main.dispatcher) {
        val vm = viewModel("d1")
        advanceUntilIdle()
        vm.onDrawn("d1")

        vm.onUnreadable("d1")

        assertEquals(true, vm.state.value is ViewerUiState.Showing)
    }

    @Test
    fun `a whisp decrypted ahead but viewed on another device meanwhile is not shown`() = runTest(main.dispatcher) {
        core.onConfirmUnviewed = { id ->
            if (id == "d2") throw CoreException.Server("Opening this whisp", 412u, "viewed", FailureReason.ALREADY_VIEWED)
        }
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()
        vm.onDisplayed("d1")
        advanceUntilIdle()

        vm.next()
        advanceUntilIdle()

        val failed = vm.state.value as ViewerUiState.Failed
        assertEquals(UiError.Failure(FailureReason.ALREADY_VIEWED), failed.error)
        assertEquals(false, "acknowledgeViewed:d2" in core.calls)
    }

    @Test
    fun `a tap before the next whisp is decrypted waits for it without opening it twice`() = runTest(main.dispatcher) {
        val gate = CompletableDeferred<Unit>()
        core.onOpenWhisp = { id ->
            if (id == "d2") gate.await()
            OpenedWhisp(id, "m-$id", "u1", MediaKind.PHOTO, "/$id.jpg")
        }
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()
        vm.onDisplayed("d1")
        advanceUntilIdle()

        vm.next()
        assertEquals(ViewerUiState.Opening(ViewerPosition(1, 2)), vm.state.value)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals("d2", (vm.state.value as ViewerUiState.Showing).whisp.deliveryId)
        assertEquals(1, core.calls.count { it == "openWhisp:d2" })
        assertEquals(1, core.calls.count { it == "confirmUnviewed:d2" })
    }

    @Test
    fun `the tapped whisp is on screen before up next clears, so its decoded photo is never dropped`() =
        runTest(main.dispatcher) {
            val vm = viewModel("d1", "d2")
            advanceUntilIdle()
            vm.onDisplayed("d1")
            advanceUntilIdle()
            // What the screen sees when up next clears (it drops photos nobody holds).
            val onScreenWhenCleared = mutableListOf<ViewerUiState>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.upNext.collect { if (it == null) onScreenWhenCleared += vm.state.value }
            }

            vm.next()
            advanceUntilIdle()

            assertEquals("d2", (onScreenWhenCleared.single() as ViewerUiState.Showing).whisp.deliveryId)
        }

    @Test
    fun `a whisp that failed to open ahead is opened again on the tap`() = runTest(main.dispatcher) {
        // Opening ahead can fail for a passing reason (a slow or busy server): the tap
        // opens it normally rather than showing that stale failure.
        var d2Attempts = 0
        core.onOpenWhisp = { id ->
            if (id == "d2" && ++d2Attempts == 1) throw CoreException.Network("timed out")
            OpenedWhisp(id, "m-$id", "u1", MediaKind.PHOTO, "/$id.jpg")
        }
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()
        vm.onDisplayed("d1")
        advanceUntilIdle()
        assertEquals(null, vm.upNext.value)

        vm.next()
        assertEquals(ViewerUiState.Opening(ViewerPosition(1, 2)), vm.state.value)
        advanceUntilIdle()

        assertEquals("d2", (vm.state.value as ViewerUiState.Showing).whisp.deliveryId)
        assertEquals(2, d2Attempts)
        assertEquals(true, telemetry.records.isEmpty())
    }

    @Test
    fun `a whisp that fails to open again offers a retry that opens it`() = runTest(main.dispatcher) {
        var d2Attempts = 0
        core.onOpenWhisp = { id ->
            if (id == "d2" && ++d2Attempts <= 2) throw CoreException.Network("timed out")
            OpenedWhisp(id, "m-$id", "u1", MediaKind.PHOTO, "/$id.jpg")
        }
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()
        vm.onDisplayed("d1")
        advanceUntilIdle()
        vm.next()
        advanceUntilIdle()
        val failed = vm.state.value as ViewerUiState.Failed
        assertEquals(true, failed.error.retryable)
        assertEquals(TelemetryRecord.Delivery.EVENT, telemetry.records.single().delivery)
        assertEquals("open", telemetry.records.single().data["stage"])

        vm.retry()
        advanceUntilIdle()

        assertEquals("d2", (vm.state.value as ViewerUiState.Showing).whisp.deliveryId)
    }

    @Test
    fun `closing releases the whisp decrypted ahead`() = runTest(main.dispatcher) {
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()
        vm.onDisplayed("d1")
        advanceUntilIdle()

        vm.close()
        advanceUntilIdle()

        assertEquals(1, core.calls.count { it == "releaseWhisp:d2" })
        assertEquals(0, core.calls.count { it == "acknowledgeViewed:d2" })
    }

    @Test
    fun `closing while the next whisp decrypts ahead releases it once it exists`() = runTest(main.dispatcher) {
        val gate = CompletableDeferred<Unit>()
        var d2Written = false
        val releasedAfterWrite = mutableListOf<String>()
        core.onOpenWhisp = { id ->
            if (id == "d2") {
                gate.await()
                d2Written = true
            }
            OpenedWhisp(id, "m-$id", "u1", MediaKind.PHOTO, "/$id.jpg")
        }
        core.onRelease = { id -> if (id == "d2" && d2Written) releasedAfterWrite += id }
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()
        vm.onDisplayed("d1")
        advanceUntilIdle()

        vm.close()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("d2"), releasedAfterWrite)
    }

    @Test
    fun `advancing past the last whisp closes and releases it once`() = runTest(main.dispatcher) {
        val vm = viewModel("d1")
        advanceUntilIdle()
        vm.onDrawn("d1")

        vm.next()
        vm.close()
        advanceUntilIdle()

        assertEquals(ViewerUiState.Closed, vm.state.value)
        assertEquals(1, core.calls.count { it == "releaseWhisp:d1" })
    }

    @Test
    fun `tapping past a drawn whisp before its fade-in finished still acknowledges it`() = runTest(main.dispatcher) {
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()
        vm.onDrawn("d1")

        vm.next()
        advanceUntilIdle()

        assertEquals(listOf("openWhisp:d1", "confirmUnviewed:d1", "acknowledgeViewed:d1", "releaseWhisp:d1", "openWhisp:d2", "confirmUnviewed:d2"), core.calls)
    }

    @Test
    fun `closing a drawn whisp before its fade-in finished still acknowledges it`() = runTest(main.dispatcher) {
        val vm = viewModel("d1")
        advanceUntilIdle()
        vm.onDrawn("d1")

        vm.close()
        vm.onDisplayed("d1")
        advanceUntilIdle()

        assertEquals(listOf("openWhisp:d1", "confirmUnviewed:d1", "acknowledgeViewed:d1", "releaseWhisp:d1"), core.calls)
    }

    @Test
    fun `closing during the bloom releases at once while the acknowledgment is still in flight`() =
        runTest(main.dispatcher) {
            // The core records the view before it answers and accepts the release in
            // either order, so the plaintext never waits on the network.
            val acknowledging = CompletableDeferred<Unit>()
            core.onAcknowledge = { acknowledging.await() }
            val vm = viewModel("d1")
            advanceUntilIdle()
            vm.onDrawn("d1")

            vm.close()
            advanceUntilIdle()

            assertEquals(listOf("openWhisp:d1", "confirmUnviewed:d1", "acknowledgeViewed:d1", "releaseWhisp:d1"), core.calls)
            acknowledging.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, core.calls.count { it == "acknowledgeViewed:d1" })
        }

    @Test
    fun `a failed acknowledgment is left to the core and not sent again`() = runTest(main.dispatcher) {
        core.onAcknowledge = { throw CoreException.Network("offline") }
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()
        vm.onDisplayed("d1")
        advanceUntilIdle()

        vm.next()
        vm.close()
        advanceUntilIdle()

        assertEquals(1, core.calls.count { it == "acknowledgeViewed:d1" })
        assertEquals(1, core.calls.count { it == "releaseWhisp:d1" })
    }

    @Test
    fun `taps during a download or before the first frame never skip a whisp`() = runTest(main.dispatcher) {
        val download = CompletableDeferred<Unit>()
        core.onOpenWhisp = { id ->
            if (id == "d1") download.await()
            OpenedWhisp(id, "m-$id", "u1", MediaKind.PHOTO, "/$id.jpg")
        }
        val vm = viewModel("d1", "d2")
        runCurrent()
        vm.next()
        runCurrent()
        assertEquals(listOf("openWhisp:d1"), core.calls)

        download.complete(Unit)
        advanceUntilIdle()
        vm.next()
        advanceUntilIdle()
        assertEquals(listOf("openWhisp:d1", "confirmUnviewed:d1"), core.calls)
        vm.onDrawn("d1")
        vm.next()
        vm.next()
        advanceUntilIdle()
        vm.onDisplayed("d1")
        vm.next()
        advanceUntilIdle()
        assertEquals("d2", (vm.state.value as ViewerUiState.Showing).whisp.deliveryId)
        assertEquals(listOf("acknowledgeViewed:d1"), core.calls.filter { it.startsWith("acknowledgeViewed") })
    }

    @Test
    fun `a lost claim response never promises an unopened whisp even after another offline retry`() = runTest(main.dispatcher) {
        core.onConfirmUnviewed = { throw CoreException.Network("offline") }
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()
        assertEquals(false, (vm.state.value as ViewerUiState.Failed).canSkipForNow)
        core.onOpenWhisp = { throw CoreException.Network("offline") }
        vm.retry()
        advanceUntilIdle()
        assertEquals(false, (vm.state.value as ViewerUiState.Failed).canSkipForNow)
    }

    @Test
    fun `a failed whisp can be skipped to the next one`() = runTest(main.dispatcher) {
        core.onOpenWhisp = { id ->
            if (id == "d1") throw CoreException.Network("offline")
            OpenedWhisp(id, "m-$id", "u1", MediaKind.VIDEO, "/$id.mp4", durationMs = 4_000uL)
        }
        val vm = viewModel("d1", "d2")
        advanceUntilIdle()
        assertEquals(UiError.Offline, (vm.state.value as ViewerUiState.Failed).error)

        vm.next()
        assertEquals(true, (vm.state.value as ViewerUiState.Failed).canSkipForNow)
        vm.skipFailed()
        advanceUntilIdle()

        assertEquals("d2", (vm.state.value as ViewerUiState.Showing).whisp.deliveryId)
        assertEquals(1, core.calls.count { it == "releaseWhisp:d1" })
        assertEquals(listOf("confirmUnviewed:d2"), core.calls.filter { it.startsWith("confirmUnviewed") })
    }

    @Test
    fun `closing while decrypting releases what was opened`() = runTest(main.dispatcher) {
        val vm = viewModel("d1")
        vm.close()
        advanceUntilIdle()

        assertEquals(ViewerUiState.Closed, vm.state.value)
        assertEquals(listOf("openWhisp:d1", "releaseWhisp:d1"), core.calls.filter { it.endsWith("d1") }.distinct())
    }

    @Test
    fun `a whisp that finishes decrypting after the viewer is cleared is still released`() = runTest(main.dispatcher) {
        // The core keeps decrypting (spawn_blocking) even if the caller is cancelled,
        // so the open must complete and the plaintext it wrote must be released.
        val decrypted = CompletableDeferred<Unit>()
        var openFinished = false
        val releasedAfterOpen = mutableListOf<String>()
        core.onOpenWhisp = { id ->
            decrypted.await()
            openFinished = true
            OpenedWhisp(id, "m-$id", "u1", MediaKind.PHOTO, "/$id.jpg")
        }
        core.onRelease = { id -> if (openFinished) releasedAfterOpen += id }
        val store = ViewModelStore()
        ViewModelProvider(
            store,
            viewModelFactory { initializer { ViewerViewModel(core, listOf("d1"), applicationScope = this@runTest) } },
        )[ViewerViewModel::class.java]
        runCurrent()

        store.clear()
        decrypted.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("d1"), releasedAfterOpen)
    }

    @Test
    fun `recreating the activity keeps the whisp open`() = runTest(main.dispatcher) {
        val releases = mutableListOf<String>()
        core.onRelease = { releases += it }
        val vm = viewModel("d1")
        runCurrent()
        vm.onStop(recreating = true)
        vm.onStart()
        advanceUntilIdle()
        assertEquals(true, vm.state.value is ViewerUiState.Showing)
        assertEquals(emptyList<String>(), releases)

        vm.onStop(recreating = false)
        advanceUntilIdle()
        assertEquals(ViewerUiState.Closed, vm.state.value)
        assertEquals(listOf("d1"), releases)
    }

    @Test
    fun `a recreated activity that never shows the viewer still releases the whisp`() = runTest(main.dispatcher) {
        val releases = mutableListOf<String>()
        core.onRelease = { releases += it }
        val vm = viewModel("d1")
        runCurrent()
        vm.onStop(recreating = true)
        advanceUntilIdle()
        assertEquals(ViewerUiState.Closed, vm.state.value)
        assertEquals(listOf("d1"), releases)
    }
}
