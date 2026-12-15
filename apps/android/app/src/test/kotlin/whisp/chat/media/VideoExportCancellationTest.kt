package whisp.chat.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A cancelled export must stop rendering before the caller frees the overlay bitmaps the
 * render threads draw into. Transformer.cancel blocks until its pipeline is released, so
 * the export is stopped once cancel returns.
 */
class VideoExportCancellationTest {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "fake-main") }
    private val main = executor.asCoroutineDispatcher()

    @After
    fun tearDown() = executor.shutdownNow().let {}

    private class FakeExport(val events: MutableList<String>) {
        @Volatile var cancelledOn: String? = null
    }

    @Test
    fun cancellingWhileExportingStopsItOnTheMainThreadBeforeCleanup() = runBlocking {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val started = CountDownLatch(1)
        var export: FakeExport? = null
        val job = launch(Dispatchers.Default) {
            try {
                VideoTranscoder.runExport(
                    main,
                    start = { _ -> FakeExport(events).also { export = it; events += "start"; started.countDown() } },
                    cancel = { it.cancelledOn = Thread.currentThread().name; events += "cancel" },
                )
            } finally {
                events += "cleanup"
            }
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertEquals(listOf("start", "cancel", "cleanup"), events.toList())
        assertTrue("${export?.cancelledOn}", export?.cancelledOn?.startsWith("fake-main") == true)
    }

    @Test
    fun cancellingDuringSetupStillStopsTheExportBeforeCleanup() = runBlocking {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val inSetup = CountDownLatch(1)
        val release = CountDownLatch(1)
        // The camera exports from viewModelScope (Main.immediate): cleanup resumes on the main
        // thread itself, without a dispatch that a queued cancel could run ahead of.
        val job = launch(main) {
            try {
                VideoTranscoder.runExport(
                    main,
                    start = { _ ->
                        inSetup.countDown()
                        // The caller is cancelled while the transformer is being built and started.
                        release.await(5, TimeUnit.SECONDS)
                        events += "start"
                        FakeExport(events)
                    },
                    cancel = { events += "cancel" },
                )
            } finally {
                events += "cleanup"
            }
        }
        assertTrue(inSetup.await(5, TimeUnit.SECONDS))
        job.cancel()
        release.countDown()
        withTimeout(5_000) { job.join() }
        assertEquals(listOf("start", "cancel", "cleanup"), events.toList())
    }

    @Test
    fun completionAndFailureNeverCancel() = runBlocking {
        val events = Collections.synchronizedList(mutableListOf<String>())
        VideoTranscoder.runExport(main, start = { finish -> finish(null); FakeExport(events) }, cancel = { events += "cancel" })
        val failure = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching {
                VideoTranscoder.runExport(
                    main,
                    start = { finish -> finish(IOException("encoder")); FakeExport(events) },
                    cancel = { events += "cancel" },
                )
            }.exceptionOrNull()
        }.await()
        assertTrue(failure is IOException && failure !is CancellationException)
        assertEquals(emptyList<String>(), events.toList())
    }

    @Test
    fun aLateCompletionAfterCancelIsIgnored() = runBlocking {
        var finish: ((Throwable?) -> Unit)? = null
        val started = CountDownLatch(1)
        val job = launch(Dispatchers.Default) {
            VideoTranscoder.runExport(
                main,
                start = { f -> finish = f; started.countDown(); Unit },
                cancel = { },
            )
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        job.cancelAndJoin()
        // Transformer may still report a result it had queued; nothing waits on it.
        finish?.invoke(null)
        finish?.invoke(IOException("late"))
        assertTrue(job.isCancelled)
    }
}
