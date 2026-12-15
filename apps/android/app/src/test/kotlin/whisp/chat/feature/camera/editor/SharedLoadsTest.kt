package whisp.chat.feature.camera.editor

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class SharedLoadsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Test
    fun cancellingTheFirstCallerLeavesTheSharedLoadToTheOthers() = runBlocking {
        val loads = SharedLoads<String, String>(scope)
        val started = AtomicInteger()
        val gate = CompletableDeferred<String>()
        val work: suspend ((String) -> Unit) -> String? = { started.incrementAndGet(); gate.await() }
        val first = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { loads.load("k", work = work) }
        val second = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { loads.load("k", work = work) }
        while (started.get() == 0) yield()
        first.cancelAndJoin()
        gate.complete("emote")
        assertEquals("emote", withTimeout(10_000) { second.await() })
        assertEquals(1, started.get())
        assertEquals(0, loads.running)
    }

    @Test
    fun theLastCallerLeavingCancelsTheWorkAndALaterCallerStartsAgain() = runBlocking {
        val loads = SharedLoads<String, String>(scope)
        val started = AtomicInteger()
        val cancelled = CompletableDeferred<Unit>()
        val abandoned = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            loads.load("k") {
                started.incrementAndGet()
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
        }
        while (started.get() == 0) yield()
        abandoned.cancelAndJoin()
        withTimeout(10_000) { cancelled.await() }
        assertEquals("again", loads.load("k") { started.incrementAndGet(); "again" })
        assertEquals(2, started.get())
    }

    @Test
    fun everyCallerGetsTheEarlyValueOnce() = runBlocking {
        val loads = SharedLoads<String, String>(scope)
        val early = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<String>()
        val work: suspend ((String) -> Unit) -> String? = { publish ->
            publish("still")
            early.complete(Unit)
            gate.await()
        }
        val seen = mutableListOf<String>()
        val first = async { loads.load("k", onEarly = { synchronized(seen) { seen += "first:$it" } }, work = work) }
        early.await()
        // Joins after the early value: still receives it.
        val late = async { loads.load("k", onEarly = { synchronized(seen) { seen += "late:$it" } }, work = work) }
        while (synchronized(seen) { seen.size } < 2) yield()
        gate.complete("animated")
        assertEquals("animated", first.await())
        assertEquals("animated", late.await())
        assertEquals(listOf("first:still", "late:still"), synchronized(seen) { seen.toList() })
        assertEquals(0, loads.running)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aTapNeverPlacesAStillAndTheFirstFrameIsDecodedOnce() {
        var still: Emote? = null
        val full = checkNotNull(Emote.decode(syntheticGif(width = 32, height = 32, frames = 6), animated = true) { still = it })
        val first = checkNotNull(still)
        assertTrue(full.animated && !first.animated)
        // The still is the animation's own first frame, not a second decode of it.
        assertSame(full.frame(0), first.frame(0))

        val placedWhileStill = TileImage.FirstFrame(first)
        assertNull("a failed full load never places the still", placedWhileStill.placement(full = null))
        assertSame(full, placedWhileStill.placement(full))
        assertSame(full, TileImage.Ready(full).placement(full = null))
        assertNull(TileImage.Failed.placement(full = null))
        assertNull(TileImage.Loading.placement(full = null))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aCancelledDecodeStopsBetweenFramesAndKeepsOnlyThePublishedStill() {
        var still: Emote? = null
        var checks = 0
        val bytes = syntheticGif(width = 32, height = 32, frames = 12)
        val cancelled = runCatching {
            Emote.decode(
                bytes,
                animated = true,
                // Every caller left after the third frame.
                ensureActive = { if (++checks > 3) throw kotlinx.coroutines.CancellationException("every caller left") },
                onFirstFrame = { still = it },
            )
        }.exceptionOrNull()
        assertTrue("cancellation propagates instead of reading as a failed tile", cancelled is kotlinx.coroutines.CancellationException)
        assertEquals("no frame decodes after cancellation", 4, checks)
        // The still a tile may already show stays usable.
        assertTrue(!checkNotNull(still).frame(0).isRecycled)
        assertTrue(Emote.decode(bytes, animated = true)?.animated == true)
    }

    @Test
    fun abandoningALoadCancelsItsDecode() = runBlocking {
        val loads = SharedLoads<String, String>(scope)
        val started = CompletableDeferred<Unit>()
        val frames = AtomicInteger()
        val caller = launch(Dispatchers.Default) {
            loads.load("gif") {
                started.complete(Unit)
                // A frame loop that checks for cancellation, as Emote.decode does.
                val context = currentCoroutineContext()
                repeat(Int.MAX_VALUE) {
                    context.ensureActive()
                    frames.incrementAndGet()
                    Thread.sleep(1)
                }
                null
            }
        }
        started.await()
        caller.cancelAndJoin()
        val stopped = frames.get()
        Thread.sleep(50)
        assertTrue("the decode stopped once its last caller left", frames.get() - stopped <= 1)
        assertEquals(0, loads.running)
    }
}
