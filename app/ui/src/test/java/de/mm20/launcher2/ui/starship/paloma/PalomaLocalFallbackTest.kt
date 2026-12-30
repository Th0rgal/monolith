package de.mm20.launcher2.ui.starship.paloma

import de.mm20.launcher2.ui.starship.MonolithAgentHarness
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PalomaLocalFallbackTest {

    @Test
    fun cascadeAppendsLocalLinferAndSkipsCloudWhenLocalModelSelected() {
        val secrets = PalomaSecrets(
            orbrouterPrimary = "https://agent-backend.thomas.md/v1",
            orbrouterFallback = "https://orbcore.thomas.md/v1",
            localLinferUrl = "http://127.0.0.1:8090/v1",
            localModel = "qwen4-35b-a3b-heretic-v3",
            orbrouterApiKey = "test-router-key",
        )

        val onlineCascade = buildPalomaEndpointCascade(secrets, PalomaModels.DEFAULT_MODEL)
        assertEquals(3, onlineCascade.size)
        assertEquals("https://agent-backend.thomas.md/v1", onlineCascade[0].baseUrl)
        assertEquals("builtin/fast", onlineCascade[0].model)
        assertFalse(onlineCascade[0].isLocalLinfer)
        assertEquals("https://orbcore.thomas.md/v1", onlineCascade[1].baseUrl)
        assertFalse(onlineCascade[1].isLocalLinfer)
        assertEquals("http://127.0.0.1:8090/v1", onlineCascade[2].baseUrl)
        assertEquals("qwen4-35b-a3b-heretic-v3", onlineCascade[2].model)
        assertNull(onlineCascade[2].apiKey)
        assertTrue(onlineCascade[2].isLocalLinfer)

        // Explicit local model goes straight to Tier 1 on 127.0.0.1:8090
        val localDirect = buildPalomaEndpointCascade(secrets, "qwen4-35b-a3b-heretic-v3")
        assertEquals(1, localDirect.size)
        assertEquals("http://127.0.0.1:8090/v1", localDirect[0].baseUrl)
        assertEquals("qwen4-35b-a3b-heretic-v3", localDirect[0].model)
        assertTrue(localDirect[0].isLocalLinfer)

        // Unprovisioned cloud secrets still allow offline on-device Heretic-v3
        val unprovisioned = PalomaSecrets(orbrouterApiKey = "")
        val offlineOnly = buildPalomaEndpointCascade(unprovisioned, PalomaModels.DEFAULT_MODEL)
        assertEquals(1, offlineOnly.size)
        assertEquals("http://127.0.0.1:8090/v1", offlineOnly[0].baseUrl)
        assertEquals("qwen4-35b-a3b-heretic-v3", offlineOnly[0].model)
        assertTrue(offlineOnly[0].isLocalLinfer)
    }

    @Test
    fun thinkStripperRemovesChainOfThoughtAcrossChunkBoundaries() {
        val stripper = PalomaThinkStripper()
        val chunks = listOf("<thi", "nk>internal ", "step 1</th", "ink>\nJ'allume ", "la lampe.")
        val streamed = chunks.joinToString("") { stripper.feed(it) } + stripper.flush()
        assertEquals("J'allume la lampe.", streamed)
    }

    @Test
    fun streamRouterFailsOverToLocalLinferPreservingPhoneToolCallsAndBilingualReplies() {
        val primaryServer = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val primaryThread = thread(isDaemon = true) {
            while (!primaryServer.isClosed) {
                val sock = try { primaryServer.accept() } catch (_: Throwable) { break }
                sock.use { s ->
                    val reader = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
                    var cl = 0
                    while (true) {
                        val h = reader.readLine() ?: break
                        if (h.isEmpty()) break
                        if (h.lowercase(java.util.Locale.ROOT).startsWith("content-length:")) {
                            cl = h.substringAfter(":").trim().toIntOrNull() ?: 0
                        }
                    }
                    if (cl > 0) reader.skip(cl.toLong())
                    val err = """{"error":"upstream offline"}""".toByteArray(StandardCharsets.UTF_8)
                    val hdr = "HTTP/1.1 503 Service Unavailable\r\nContent-Type: application/json\r\nContent-Length: ${err.size}\r\nConnection: close\r\n\r\n"
                    s.getOutputStream().write(hdr.toByteArray(StandardCharsets.UTF_8))
                    s.getOutputStream().write(err)
                    s.getOutputStream().flush()
                }
            }
        }

        val localCaptured = CopyOnWriteArrayList<JSONObject>()
        val localAuthHeaders = CopyOnWriteArrayList<String?>()
        val localServer = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val localThread = thread(isDaemon = true) {
            while (!localServer.isClosed) {
                val sock = try { localServer.accept() } catch (_: Throwable) { break }
                sock.use { s ->
                    val reader = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
                    reader.readLine()
                    var cl = 0
                    var auth: String? = null
                    while (true) {
                        val h = reader.readLine() ?: break
                        if (h.isEmpty()) break
                        val low = h.lowercase(java.util.Locale.ROOT)
                        if (low.startsWith("content-length:")) {
                            cl = h.substringAfter(":").trim().toIntOrNull() ?: 0
                        } else if (low.startsWith("authorization:")) {
                            auth = h.substringAfter(":").trim()
                        }
                    }
                    localAuthHeaders.add(auth)
                    val buf = CharArray(cl)
                    var read = 0
                    while (read < cl) {
                        val n = reader.read(buf, read, cl - read)
                        if (n <= 0) break
                        read += n
                    }
                    localCaptured.add(JSONObject(String(buf, 0, read)))
                    val sse = listOf(
                        """data: {"choices":[{"delta":{"content":"<think>offline fallback</think>J'active la lampe."}}]}""",
                        """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_torch","type":"function","function":{"name":"phone_system","arguments":"{\"action\":\"flashlight\",\"state\":\"on\"}"}}]}}]}""",
                        "data: [DONE]",
                    ).joinToString("\n\n", postfix = "\n\n").toByteArray(StandardCharsets.UTF_8)
                    val hdr = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: ${sse.size}\r\nConnection: close\r\n\r\n"
                    s.getOutputStream().write(hdr.toByteArray(StandardCharsets.UTF_8))
                    s.getOutputStream().write(sse)
                    s.getOutputStream().flush()
                }
            }
        }
        try {
            val secrets = PalomaSecrets(
                orbrouterPrimary = "http://127.0.0.1:${primaryServer.localPort}/v1",
                orbrouterFallback = "http://127.0.0.1:1/v1", // closed port -> connection refused
                localLinferUrl = "http://127.0.0.1:${localServer.localPort}/v1",
                localModel = "qwen4-35b-a3b-heretic-v3",
                orbrouterApiKey = "test-key",
            )
            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", "Paloma"))
                .put(JSONObject().put("role", "user").put("content", "Allume la lampe torche"))
            val tools = JSONArray().put(
                JSONObject()
                    .put("type", "function")
                    .put("function", JSONObject().put("name", "phone_system"))
            )
            val deltas = StringBuilder()
            val resp = PalomaHarness.streamRouterWithFailover(
                secrets = secrets,
                model = PalomaModels.DEFAULT_MODEL,
                messages = messages,
                tools = tools,
                allowTools = true,
                onTextDelta = { deltas.append(it) },
            )
            assertEquals("J'active la lampe.", deltas.toString())
            assertEquals(1, localCaptured.size)
            assertEquals("qwen4-35b-a3b-heretic-v3", localCaptured[0].getString("model"))
            assertNull(localAuthHeaders[0])

            val msg = resp.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            assertEquals("J'active la lampe.", msg.getString("content"))
            val toolCalls = msg.getJSONArray("tool_calls")
            assertEquals(1, toolCalls.length())
            assertEquals("phone_system", toolCalls.getJSONObject(0).getJSONObject("function").getString("name"))
        } finally {
            primaryServer.close()
            localServer.close()
            primaryThread.join(500L)
            localThread.join(500L)
        }
    }

    @Test
    fun monolithNormalizeOpenAiV1BaseAvoidsDuplicateV1Suffix() {
        assertEquals("http://127.0.0.1:8090/v1", MonolithAgentHarness.normalizeOpenAiV1Base("http://127.0.0.1:8090/v1"))
        assertEquals("http://127.0.0.1:8090/v1", MonolithAgentHarness.normalizeOpenAiV1Base("http://127.0.0.1:8090"))
        assertEquals("https://orbrouter.thomas.md/v1", MonolithAgentHarness.normalizeOpenAiV1Base("https://orbrouter.thomas.md/v1/"))
    }
}
