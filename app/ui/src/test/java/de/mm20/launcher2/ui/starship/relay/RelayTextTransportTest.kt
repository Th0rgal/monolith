package de.mm20.launcher2.ui.starship.relay

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.*
import org.junit.Test

class RelayTextTransportTest {
    private class Connection(
        val failure: IOException? = null,
        val status: Int = 200,
    ) : HttpURLConnection(URI("https://example.invalid").toURL()) {
        val body = ByteArrayOutputStream()
        var closed = false
        override fun connect() { failure?.let { throw it } }
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun getOutputStream() = body
        override fun getInputStream() = "ok".byteInputStream()
        override fun getErrorStream() = "error".byteInputStream()
        override fun getResponseCode(): Int {
            if (status == 0) throw SocketTimeoutException()
            return status
        }
    }

    private fun send(vararg connections: Connection): Pair<Int, String> {
        val attempts = connections.iterator()
        return postRelayText("unused", "test", "Olá", open = { attempts.next() }, backoff = {})
    }

    @Test fun reconnectsBeforeWriting() {
        val first = Connection(UnknownHostException())
        val second = Connection()
        assertEquals(200 to "ok", send(first, second))
        assertEquals(0, first.body.size())
        assertEquals("Olá", second.body.toString("UTF-8"))
        assertTrue(first.closed && second.closed)
    }

    @Test fun stopsAfterTwoFailedConnections() {
        assertThrows(RelayConnectionException::class.java) {
            send(Connection(SocketTimeoutException()), Connection(UnknownHostException()))
        }
    }

    @Test fun doesNotRetryTlsFailure() {
        assertThrows(RelayConnectionException::class.java) { send(Connection(SSLHandshakeException("test"))) }
    }

    @Test fun doesNotReplayAfterResponseTimeout() {
        val conn = Connection(status = 0)
        assertThrows(SocketTimeoutException::class.java) { send(conn) }
        assertEquals("Olá", conn.body.toString("UTF-8"))
        assertTrue(conn.closed)
    }

    @Test fun doesNotReplayHttpErrors() {
        assertEquals(502 to "error", send(Connection(status = 502)))
    }
}
