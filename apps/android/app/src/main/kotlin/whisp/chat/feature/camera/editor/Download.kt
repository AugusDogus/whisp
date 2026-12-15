package whisp.chat.feature.camera.editor

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.coroutines.resumeWithException

/** A response larger than the download's limit. */
internal class OversizedResponse : IOException("Oversized 7TV response")

/**
 * Downloads at most [limit] bytes of a 200 response. The body is read on OkHttp's
 * dispatcher, whose per-host limit bounds concurrent transfers, and the caller waits
 * until it is complete. Cancelling the caller cancels the call itself, which aborts a
 * connect or a body read in progress, so an abandoned transfer frees its connection
 * and dispatcher slot at once instead of blocking until the read timeout.
 */
internal suspend fun OkHttpClient.download(request: Request, limit: Int): ByteArray =
    suspendCancellableCoroutine { continuation ->
        val call = newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            // Results after a cancellation are dropped.
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                // Any failure, not only IOException, must reach the caller instead of leaving it waiting.
                continuation.resumeWith(runCatching { response.use { it.readLimited(limit) } })
            }
        })
    }

private fun Response.readLimited(limit: Int): ByteArray {
    if (code != 200) throw IOException("7TV HTTP $code")
    val body = body ?: throw IOException("Empty 7TV response")
    val contentLength = body.contentLength()
    if (contentLength > limit) throw OversizedResponse()
    val output = ByteArrayOutputStream(if (contentLength in 1..limit) contentLength.toInt() else 16_384)
    val chunk = ByteArray(16_384)
    body.byteStream().use { input ->
        while (true) {
            val count = input.read(chunk)
            if (count < 0) break
            if (output.size() + count > limit) throw OversizedResponse()
            output.write(chunk, 0, count)
        }
    }
    return output.toByteArray()
}
