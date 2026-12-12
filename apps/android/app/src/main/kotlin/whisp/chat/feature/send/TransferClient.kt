package whisp.chat.feature.send

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import whisp.chat.core.TransferOutcome
import whisp.chat.core.UploadTransfer
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Native half of `SendStep.Upload`: performs the HTTP request Rust prepared. */
fun interface TransferClient {
    suspend fun upload(transfer: UploadTransfer): TransferOutcome
}

/**
 * Streams `transfer.bodyPath` with exactly `transfer.headers`, fixed-length, no
 * redirects. Rust judges success from the status code, so any HTTP answer is
 * `Completed`; only a transport failure is `TransportError`. The URL is presigned:
 * it is never logged.
 */
object HttpTransferClient : TransferClient {
    private const val BUFFER_BYTES = 64 * 1024

    override suspend fun upload(transfer: UploadTransfer): TransferOutcome = withContext(Dispatchers.IO) {
        val body = File(transfer.bodyPath)
        val connection = try {
            URL(transfer.url).openConnection() as HttpURLConnection
        } catch (e: IOException) {
            return@withContext TransferOutcome.TransportError
        }
        try {
            connection.requestMethod = transfer.method
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 30_000
            connection.readTimeout = 120_000
            connection.doOutput = true
            transfer.headers.forEach { connection.setRequestProperty(it.name, it.value) }
            connection.setFixedLengthStreamingMode(body.length())
            connection.outputStream.use { output ->
                body.inputStream().use { input ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
            TransferOutcome.Completed(connection.responseCode.toUShort())
        } catch (e: IOException) {
            TransferOutcome.TransportError
        } finally {
            connection.disconnect()
        }
    }
}
