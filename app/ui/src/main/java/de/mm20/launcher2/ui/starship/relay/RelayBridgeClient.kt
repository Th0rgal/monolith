package de.mm20.launcher2.ui.starship.relay

import android.content.Context
import android.util.Log
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

data class RelayBridgePairing(
    val channel: String,
    val mode: String,
    val deepLink: String,
    val pairCode: String,
    val qrPayload: String,
    val qrPngB64: String,
    val instructions: String,
    val state: String,
    val error: String,
    val expiresInSec: Int,
)

data class RelayBridgeStatus(
    val channel: String,
    val label: String,
    val status: String,
    val connected: Boolean,
    val detail: String,
    val account: String,
    val serviceActive: Boolean,
    val canReconnect: Boolean,
    val pairing: RelayBridgePairing? = null,
)

data class RelayReconnectResult(
    val ok: Boolean,
    val channel: String,
    val mode: String = "",
    val status: String = "",
    val pairing: RelayBridgePairing? = null,
    val error: String = "",
)

/**
 * Client for DGX Spark `/api/relay/bridges/` endpoints: monitors live Signal/WhatsApp/Telegram
 * bridge health and triggers interactive phone-side reconnect / pairing sessions.
 */
object RelayBridgeClient {
    private const val TAG = "RelayBridges"
    private const val RECONNECT_READ_TIMEOUT_MS = 25_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _bridges = MutableStateFlow<List<RelayBridgeStatus>>(emptyList())
    val bridges: StateFlow<List<RelayBridgeStatus>> = _bridges.asStateFlow()

    fun refreshStatusAsync(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            runCatching { fetchStatusBlocking(appContext) }
                .onFailure { Log.d(TAG, "status refresh error: ${it.javaClass.simpleName}") }
        }
    }

    fun fetchStatusBlocking(context: Context): List<RelayBridgeStatus>? {
        val config = RelayGateway.loadConfig(context) ?: return null
        var conn: HttpURLConnection? = null
        return try {
            conn = RelayGateway.openGet(
                url = "${config.baseUrl}/api/relay/bridges/status",
                token = config.token,
                acceptJson = true,
            )
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val parsed = parseStatusJson(body)
            _bridges.value = parsed
            parsed
        } catch (t: Throwable) {
            Log.d(TAG, "status fetch failed: ${t.javaClass.simpleName}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    fun triggerReconnectBlocking(
        context: Context,
        channelCode: String,
        phone: String = "",
        forceRelink: Boolean = false,
    ): RelayReconnectResult {
        val config = RelayGateway.loadConfig(context)
            ?: return RelayReconnectResult(ok = false, channel = channelCode, error = "Gateway not configured")
        var conn: HttpURLConnection? = null
        return try {
            val url = "${config.baseUrl}/api/relay/bridges/${channelCode.uppercase()}/reconnect"
            conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = RELAY_HTTP_CONNECT_TIMEOUT_MS
                readTimeout = RECONNECT_READ_TIMEOUT_MS
                setRequestProperty("Authorization", "Bearer ${config.token}")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                doOutput = true
            }
            val payload = JSONObject().apply {
                put("phone", phone.trim())
                put("force_relink", forceRelink)
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                return RelayReconnectResult(
                    ok = false,
                    channel = channelCode,
                    error = raw.take(180).ifBlank { "HTTP $code" },
                )
            }
            val obj = JSONObject(raw)
            val pairingObj = obj.optJSONObject("pairing")
            val result = RelayReconnectResult(
                ok = obj.optBoolean("ok", false),
                channel = obj.optNonNullString("channel").ifBlank { channelCode },
                mode = obj.optNonNullString("mode"),
                status = obj.optNonNullString("status"),
                pairing = pairingObj?.let(::parsePairingObj),
                error = obj.optNonNullString("error"),
            )
            // Refresh cached status so UI updates immediately
            fetchStatusBlocking(context)
            result
        } catch (t: Throwable) {
            RelayReconnectResult(
                ok = false,
                channel = channelCode,
                error = t.message ?: t.javaClass.simpleName,
            )
        } finally {
            conn?.disconnect()
        }
    }

    fun cancelReconnectBlocking(context: Context, channelCode: String) {
        val config = RelayGateway.loadConfig(context) ?: return
        var conn: HttpURLConnection? = null
        try {
            conn = RelayGateway.openPost(
                url = "${config.baseUrl}/api/relay/bridges/${channelCode.uppercase()}/cancel",
                token = config.token,
            )
            conn.responseCode
            fetchStatusBlocking(context)
        } catch (_: Throwable) {
        } finally {
            conn?.disconnect()
        }
    }

    /** Sends or removes an emoji reaction via DGX Spark `POST /api/relay/react` (currently Signal). */
    fun sendReactionBlocking(
        context: Context,
        channelCode: String,
        chatJid: String,
        targetTsMs: Long,
        emoji: String,
        remove: Boolean = false,
        senderHint: String = "",
        bodyHint: String = "",
    ): Result<Unit> {
        val config = RelayGateway.loadConfig(context)
            ?: return Result.failure(IllegalStateException("Gateway not configured"))
        var conn: HttpURLConnection? = null
        return try {
            val url = "${config.baseUrl}/api/relay/react"
            conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = RELAY_HTTP_CONNECT_TIMEOUT_MS
                readTimeout = 20_000
                setRequestProperty("Authorization", "Bearer ${config.token}")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                doOutput = true
            }
            val payload = JSONObject().apply {
                put("channel", channelCode.uppercase())
                put("chat_jid", chatJid.trim())
                put("target_ts_ms", targetTsMs)
                put("emoji", emoji.trim())
                put("remove", remove)
                put("sender_hint", senderHint.trim())
                put("body_hint", bodyHint.trim().take(120))
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            val code = conn.responseCode
            if (code in 200..299) {
                Result.success(Unit)
            } else {
                val err = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                Result.failure(IllegalStateException(err.take(180).ifBlank { "HTTP $code" }))
            }
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            conn?.disconnect()
        }
    }

    internal fun parseStatusJson(raw: String): List<RelayBridgeStatus> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        return try {
            val root = JSONObject(trimmed)
            val arr = root.optJSONArray("bridges") ?: return emptyList()
            val out = ArrayList<RelayBridgeStatus>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val pairingObj = obj.optJSONObject("pairing")
                out.add(
                    RelayBridgeStatus(
                        channel = obj.optNonNullString("channel"),
                        label = obj.optNonNullString("label"),
                        status = obj.optNonNullString("status"),
                        connected = obj.optBoolean("connected", false),
                        detail = obj.optNonNullString("detail"),
                        account = obj.optNonNullString("account"),
                        serviceActive = obj.optBoolean("service_active", false),
                        canReconnect = obj.optBoolean("can_reconnect", true),
                        pairing = pairingObj?.let(::parsePairingObj),
                    ),
                )
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun parsePairingObj(obj: JSONObject): RelayBridgePairing = RelayBridgePairing(
        channel = obj.optNonNullString("channel"),
        mode = obj.optNonNullString("mode"),
        deepLink = obj.optNonNullString("deep_link"),
        pairCode = obj.optNonNullString("pair_code"),
        qrPayload = obj.optNonNullString("qr_payload"),
        qrPngB64 = obj.optNonNullString("qr_png_b64"),
        instructions = obj.optNonNullString("instructions"),
        state = obj.optNonNullString("state"),
        error = obj.optNonNullString("error"),
        expiresInSec = obj.optInt("expires_in_sec", 0),
    )
}
