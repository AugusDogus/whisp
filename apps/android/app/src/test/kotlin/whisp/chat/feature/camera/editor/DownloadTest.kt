package whisp.chat.feature.camera.editor

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * A raw local server sends headers and a little body, then stalls, as a slow CDN does.
 * An abandoned download must close its connection at once rather than block a network
 * slot until the read timeout; a download someone still waits on must complete.
 */
class DownloadTest {
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val bodyReads = Semaphore(0)
    private val client = OkHttpClient.Builder()
        .readTimeout(60, TimeUnit.SECONDS)
        .eventListener(object : EventListener() {
            override fun responseBodyStart(call: Call) = bodyReads.release()
        })
        .build()
    private val url = "http://127.0.0.1:${server.localPort}/emote"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() {
        scope.cancel()
        server.close()
        client.dispatcher.executorService.shutdownNow()
        client.connectionPool.evictAll()
    }

    /** Accepts one connection, sends [head] then [prefix] of a [length] byte body, then waits for [rest]. */
    private class Stalled(server: ServerSocket, length: Int, prefix: ByteArray, rest: CompletableDeferred<ByteArray>?) {
        val sent = CountDownLatch(1)
        val closedByClient = CountDownLatch(1)
        private lateinit var socket: Socket

        init {
            thread(isDaemon = true) {
                socket = server.accept()
                val input = socket.getInputStream().bufferedReader()
                while (input.readLine()?.isNotEmpty() == true) Unit
                val output = socket.getOutputStream()
                output.write("HTTP/1.1 200 OK\r\nContent-Length: $length\r\nConnection: close\r\n\r\n".toByteArray())
                output.write(prefix)
                output.flush()
                sent.countDown()
                if (rest != null) {
                    output.write(runBlocking { rest.await() })
                    output.flush()
                }
                try {
                    // A cancelled call closes its socket: the read sees end of stream or a reset.
                    if (socket.getInputStream().read() < 0) closedByClient.countDown()
                } catch (_: IOException) {
                    closedByClient.countDown()
                }
            }
        }
    }

    @Test
    fun abandoningADownloadMidBodyClosesTheConnectionPromptly() = runBlocking {
        val server = Stalled(server, length = 1_000_000, prefix = ByteArray(10), rest = null)
        val idle = CountDownLatch(1)
        client.dispatcher.idleCallback = Runnable { idle.countDown() }
        val download = scope.async { client.download(Request.Builder().url(url).build(), limit = 4_000_000) }
        assertTrue("the body read never started", bodyReads.tryAcquire(10, TimeUnit.SECONDS))
        val cancelled = TimeSource.Monotonic.markNow()
        download.cancel()
        withTimeout(5.seconds) { download.join() }
        assertTrue("the connection stayed open", server.closedByClient.await(5, TimeUnit.SECONDS))
        // OkHttp releases the dispatcher slot after the callback returns, which can follow socket EOF.
        assertTrue("the dispatcher stayed busy", idle.await(5, TimeUnit.SECONDS))
        assertTrue("took ${cancelled.elapsedNow()}", cancelled.elapsedNow() < 5.seconds)
        assertEquals(0, client.dispatcher.runningCallsCount())
    }

    @Test
    fun aSharedDownloadSurvivesOneWaiterLeavingAndStopsWhenTheLastLeaves() = runBlocking {
        val loads = SharedLoads<String, ByteArray>(scope)
        val body = ByteArray(64 * 1024) { it.toByte() }
        val rest = CompletableDeferred<ByteArray>()
        Stalled(server, length = body.size, prefix = body.copyOf(10), rest = rest)
        val work: suspend ((ByteArray) -> Unit) -> ByteArray? = {
            client.download(Request.Builder().url(url).build(), limit = 4_000_000)
        }
        val leaving = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { loads.load("k", work = work) }
        val staying = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { loads.load("k", work = work) }
        assertTrue("the shared body read never started", bodyReads.tryAcquire(10, TimeUnit.SECONDS))
        leaving.cancel()
        leaving.join()
        rest.complete(body.copyOfRange(10, body.size))
        assertArrayEquals(body, withTimeout(10.seconds) { staying.await() })
        assertEquals(0, loads.running)

        // Now the only waiter of a stalled download leaves: the transfer itself stops.
        val stalled = Stalled(server, length = 1_000_000, prefix = ByteArray(10), rest = null)
        val abandoned = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { loads.load("k", work = work) }
        assertTrue("the second body read never started", bodyReads.tryAcquire(10, TimeUnit.SECONDS))
        abandoned.cancel()
        assertTrue("the abandoned transfer kept its connection", stalled.closedByClient.await(5, TimeUnit.SECONDS))
        withTimeout(5.seconds) { while (loads.running > 0) kotlinx.coroutines.yield() }
    }

    @Test
    fun responsesOverTheLimitAreRejectedWithOrWithoutALength() = runBlocking {
        val declared = Stalled(server, length = 100, prefix = ByteArray(100), rest = null)
        val error = runCatching { client.download(Request.Builder().url(url).build(), limit = 50) }.exceptionOrNull()
        assertTrue("$error", error is OversizedResponse)
        assertTrue(declared.sent.await(1, TimeUnit.SECONDS))
        // No Content-Length: the stream is cut off once it passes the limit.
        thread(isDaemon = true) {
            server.accept().use { socket ->
                val input = socket.getInputStream().bufferedReader()
                while (input.readLine()?.isNotEmpty() == true) Unit
                socket.getOutputStream().apply {
                    write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n".toByteArray())
                    write(ByteArray(80_000))
                    flush()
                }
            }
        }
        val streamed = runCatching { client.download(Request.Builder().url(url).build(), limit = 50_000) }.exceptionOrNull()
        assertTrue("$streamed", streamed is OversizedResponse)
    }
}
