package whisp.chat.feature.camera.editor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * One in-flight load per key, shared by every caller that asks while it runs.
 *
 * The work runs in [scope], not in the first caller, so cancelling any caller
 * (a tile scrolled away, a picker closed) cancels only that caller's wait. The
 * work itself is cancelled once its last caller leaves, so abandoned loads
 * stop instead of running on. A later caller then starts a fresh load.
 *
 * The work may publish one early value (an animated emote's first frame)
 * before its result. Callers that asked for it receive it on their own
 * context, unless the result arrived first.
 */
internal class SharedLoads<K : Any, V : Any>(private val scope: CoroutineScope) {
    private inner class Load(private val key: K, work: suspend (publishEarly: (V) -> Unit) -> V?) {
        val early = MutableStateFlow<V?>(null)
        val result: Deferred<V?> = scope.async(start = CoroutineStart.LAZY) {
            try {
                work { early.value = it }
            } finally {
                inFlight.remove(key, this@Load)
            }
        }
        private var waiters = 0
        private var abandoned = false

        fun join(): Boolean = synchronized(this) {
            if (abandoned) return false
            waiters++
            true
        }

        fun leave() {
            val abandon = synchronized(this) {
                waiters--
                (waiters == 0 && !result.isCompleted).also { if (it) abandoned = true }
            }
            if (!abandon) return
            result.cancel()
            // Outside the lock: `compute` holds the map bin while it joins. A
            // load cancelled before it started never reaches its own cleanup.
            inFlight.remove(key, this)
        }
    }

    private val inFlight = ConcurrentHashMap<K, Load>()

    /** Loads currently running, for tests. */
    val running: Int get() = inFlight.size

    suspend fun load(
        key: K,
        onEarly: ((V) -> Unit)? = null,
        work: suspend (publishEarly: (V) -> Unit) -> V?,
    ): V? {
        val load = checkNotNull(
            inFlight.compute(key) { _, current ->
                if (current != null && current.join()) current else Load(key, work).also { it.join() }
            },
        )
        try {
            load.result.start()
            return coroutineScope {
                val early = onEarly?.let { deliver -> launch { deliver(load.early.filterNotNull().first()) } }
                val value = load.result.await()
                early?.cancel()
                value
            }
        } finally {
            load.leave()
        }
    }
}
