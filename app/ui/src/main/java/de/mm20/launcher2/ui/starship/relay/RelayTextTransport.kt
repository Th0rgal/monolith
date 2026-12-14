package de.mm20.launcher2.ui.starship.relay

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import javax.net.ssl.SSLException

internal class RelayConnectionException(cause: IOException) :
    IOException("Couldn’t connect to Relay. Check your connection and retry.", cause)

// Non-SMS bridge sends have no idempotency key. Only retry connection setup,
// before the first byte of the message can have reached the gateway.
internal fun postRelayText(
    url: String,
    token: String,
    payload: String,
    open: () -> HttpURLConnection = { URI(url).toURL().openConnection() as HttpURLConnection },
    backoff: () -> Unit = { Thread.sleep(750) },
): Pair<Int, String> {
    val bytes = payload.toByteArray(Charsets.UTF_8)
    for (attempt in 0..1) {
        val conn = open()
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = RELAY_HTTP_CONNECT_TIMEOUT_MS
            // Allow time for recipient resolution, bridge RPC and archive write.
            conn.readTimeout = 45_000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(bytes.size)
            try {
                conn.connect()
            } catch (e: IOException) {
                if (attempt == 0 && e !is SSLException) {
                    backoff()
                    continue
                }
                throw RelayConnectionException(e)
            }
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            return code to stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        } finally {
            conn.disconnect()
        }
    }
    error("Unreachable")
}
