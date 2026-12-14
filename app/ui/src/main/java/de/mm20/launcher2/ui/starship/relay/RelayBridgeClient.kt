package de.mm20.launcher2.ui.starship.relay

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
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

data class RelaySendResult(
    val ok: Boolean,
    val channel: String,
    val chatJid: String = "",
    val msgId: String = "",
    val ts: Long = 0L,
    val live: Boolean = false,
    val expiresAt: Long = 0L,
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

    /** Sends a text message directly via DGX Spark `POST /api/relay/send` (TG / WA / SG). */
    fun sendMessageBlocking(
        context: Context,
        channelCode: String,
        chatJid: String,
        phoneOrHandle: String = "",
        rawTitle: String = "",
        text: String,
        replyToSender: String = "",
        replyToText: String = "",
    ): RelaySendResult {
        val config = RelayGateway.loadConfig(context)
            ?: return RelaySendResult(ok = false, channel = channelCode, error = "Gateway not configured")
        val uncertain = "Send unconfirmed. Check the conversation before retrying."
        return try {
            val payload = JSONObject().apply {
                put("channel", channelCode.uppercase())
                put("chat_jid", chatJid.trim())
                put("phone_or_handle", phoneOrHandle.trim())
                put("raw_title", rawTitle.trim())
                put("text", text)
                if (replyToSender.isNotBlank()) put("reply_to_sender", replyToSender.trim())
                if (replyToText.isNotBlank()) put("reply_to_text", replyToText.trim().take(240))
            }
            val (code, raw) = postRelayText(
                "${config.baseUrl}/api/relay/send", config.token, payload.toString(),
            )
            if (code !in 200..299) {
                return RelaySendResult(
                    ok = false,
                    channel = channelCode,
                    error = if (code in 400..499) parseErrorDetail(raw).ifBlank { "HTTP $code" }
                        else "$uncertain (HTTP $code)",
                )
            }
            val obj = JSONObject(raw)
            if (!obj.optBoolean("ok", false)) {
                val reason = obj.optNonNullString("error").ifBlank { uncertain }
                return RelaySendResult(false, channelCode, error = reason)
            }
            RelaySendResult(
                ok = true,
                channel = obj.optNonNullString("channel").ifBlank { channelCode },
                chatJid = obj.optNonNullString("chat_jid"),
                msgId = obj.optNonNullString("msg_id"),
                ts = obj.optLong("ts", 0L),
            )
        } catch (e: RelayConnectionException) {
            RelaySendResult(false, channelCode, error = e.message.orEmpty())
        } catch (e: Exception) {
            RelaySendResult(false, channelCode, error = uncertain)
        }
    }

    /** Sends a static or temporary live location via DGX Spark `POST /api/relay/send_location`. */
    fun sendLocationBlocking(
        context: Context,
        channelCode: String,
        chatJid: String,
        phoneOrHandle: String = "",
        rawTitle: String = "",
        latitude: Double,
        longitude: Double,
        accuracyM: Int = 15,
        liveDurationSec: Int = 0,
        label: String = "",
    ): RelaySendResult {
        val config = RelayGateway.loadConfig(context)
            ?: return RelaySendResult(ok = false, channel = channelCode, error = "Gateway not configured")
        var conn: HttpURLConnection? = null
        return try {
            val url = "${config.baseUrl}/api/relay/send_location"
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
                put("phone_or_handle", phoneOrHandle.trim())
                put("raw_title", rawTitle.trim())
                put("latitude", latitude)
                put("longitude", longitude)
                put("accuracy_m", accuracyM.coerceAtLeast(1))
                put("live_duration_sec", liveDurationSec.coerceAtLeast(0))
                put("label", label.trim())
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                return RelaySendResult(
                    ok = false,
                    channel = channelCode,
                    error = parseErrorDetail(raw).ifBlank { "HTTP $code" },
                )
            }
            val obj = JSONObject(raw)
            RelaySendResult(
                ok = obj.optBoolean("ok", true),
                channel = obj.optNonNullString("channel").ifBlank { channelCode },
                chatJid = obj.optNonNullString("chat_jid"),
                msgId = obj.optNonNullString("msg_id"),
                ts = obj.optLong("ts", 0L),
                live = obj.optBoolean("live", liveDurationSec > 0),
                expiresAt = obj.optLong("expires_at", 0L),
            )
        } catch (t: Throwable) {
            RelaySendResult(
                ok = false,
                channel = channelCode,
                error = t.message ?: t.javaClass.simpleName,
            )
        } finally {
            conn?.disconnect()
        }
    }

    /** Pushes a live location update or stops an active live share (`POST /api/relay/update_location`). */
    fun updateLocationBlocking(
        context: Context,
        channelCode: String,
        chatJid: String,
        msgId: String,
        latitude: Double,
        longitude: Double,
        accuracyM: Int = 15,
        stop: Boolean = false,
    ): Boolean {
        val config = RelayGateway.loadConfig(context) ?: return false
        var conn: HttpURLConnection? = null
        return try {
            val url = "${config.baseUrl}/api/relay/update_location"
            conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = RELAY_HTTP_CONNECT_TIMEOUT_MS
                readTimeout = 15_000
                setRequestProperty("Authorization", "Bearer ${config.token}")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                doOutput = true
            }
            val payload = JSONObject().apply {
                put("channel", channelCode.uppercase())
                put("chat_jid", chatJid.trim())
                put("msg_id", msgId.trim())
                put("latitude", latitude)
                put("longitude", longitude)
                put("accuracy_m", accuracyM.coerceAtLeast(1))
                put("stop", stop)
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            conn.responseCode in 200..299
        } catch (_: Throwable) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    private fun parseErrorDetail(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return ""
        return try {
            val obj = JSONObject(t)
            obj.optNonNullString("detail").ifBlank { obj.optNonNullString("error") }.ifBlank { t.take(180) }
        } catch (_: Throwable) {
            t.take(180)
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

    internal fun queryDisplayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = c.getString(idx)?.trim().orEmpty()
                        if (name.isNotEmpty()) return name
                    }
                }
            }
        }
        return "attachment_${System.currentTimeMillis()}"
    }

    private fun mimeToKind(mime: String): RelayAttachments.Kind = when {
        mime.startsWith("image/", ignoreCase = true) -> RelayAttachments.Kind.IMAGE
        mime.startsWith("video/", ignoreCase = true) -> RelayAttachments.Kind.VIDEO
        mime.startsWith("audio/", ignoreCase = true) -> RelayAttachments.Kind.AUDIO
        else -> RelayAttachments.Kind.DOCUMENT
    }

    /** Sends an image or file via DGX Spark `POST /api/relay/send_media` (WA / SG / TG). */
    fun sendMediaBlocking(
        context: Context,
        channelCode: String,
        chatJid: String,
        phoneOrHandle: String = "",
        rawTitle: String = "",
        file: File,
        filename: String,
        mimeType: String,
        caption: String = "",
    ): RelaySendResult {
        val config = RelayGateway.loadConfig(context)
            ?: return RelaySendResult(ok = false, channel = channelCode, error = "Gateway not configured")
        if (!file.isFile || file.length() <= 0L) {
            return RelaySendResult(ok = false, channel = channelCode, error = "Empty file")
        }
        if (file.length() > 15L * 1024L * 1024L) {
            return RelaySendResult(ok = false, channel = channelCode, error = "File exceeds 15 MB limit")
        }
        var conn: HttpURLConnection? = null
        return try {
            val url = "${config.baseUrl}/api/relay/send_media"
            conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = RELAY_HTTP_CONNECT_TIMEOUT_MS
                readTimeout = 75_000
                setRequestProperty("Authorization", "Bearer ${config.token}")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                doOutput = true
            }
            val b64 = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
            val payload = JSONObject().apply {
                put("channel", channelCode.uppercase())
                put("chat_jid", chatJid.trim())
                put("phone_or_handle", phoneOrHandle.trim())
                put("raw_title", rawTitle.trim())
                put("filename", filename)
                put("mime", mimeType)
                put("caption", caption.trim())
                put("data_b64", b64)
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                return RelaySendResult(
                    ok = false,
                    channel = channelCode,
                    error = parseErrorDetail(raw).ifBlank { "HTTP $code" },
                )
            }
            val obj = JSONObject(raw)
            RelaySendResult(
                ok = obj.optBoolean("ok", true),
                channel = obj.optNonNullString("channel").ifBlank { channelCode },
                chatJid = obj.optNonNullString("chat_jid"),
                msgId = obj.optNonNullString("msg_id"),
                ts = obj.optLong("ts", 0L),
            )
        } catch (t: Throwable) {
            RelaySendResult(
                ok = false,
                channel = channelCode,
                error = t.message ?: t.javaClass.simpleName,
            )
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Copies a user-picked [Uri] into `relay_media/`, sends it over DGX Spark when supported
     * (`WA`/`SG`/`TG`), or opens a targeted Android `ACTION_SEND` handoff for SMS/MMS only.
     */
    fun sendAttachmentBlocking(
        context: Context,
        contactId: Long,
        identity: RelayIdentity,
        uri: Uri,
        caption: String = "",
    ): Pair<Boolean, String?> {
        val appContext = context.applicationContext
        val rawName = queryDisplayName(appContext, uri)
        val safeName = rawName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80).ifBlank { "file_${System.currentTimeMillis()}" }
        val mime = appContext.contentResolver.getType(uri)?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        val mediaDir = File(appContext.filesDir, "relay_media").apply { mkdirs() }
        val dst = File(mediaDir, "out_${System.currentTimeMillis()}_$safeName")
        val copied = runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                dst.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > 15 * 1024 * 1024) break
                        output.write(buffer, 0, count)
                    }
                    if (total > 15 * 1024 * 1024) {
                        dst.delete()
                        return false to "File exceeds 15 MB limit"
                    }
                }
            } != null && dst.length() > 0L
        }.getOrDefault(false)
        if (!copied) {
            dst.delete()
            return false to "Could not read selected file"
        }

        val kind = mimeToKind(mime)
        val bodyLabel = caption.trim().ifBlank {
            when (kind) {
                RelayAttachments.Kind.IMAGE -> "📷 Photo"
                RelayAttachments.Kind.VIDEO -> "🎬 Video"
                RelayAttachments.Kind.AUDIO -> "🎤 Audio"
                else -> "📄 $rawName"
            }
        }

        if (identity.channel != RelayChannel.SMS) {
            val chatJid = identity.externalKey.ifBlank { identity.conversationKey }
            val res = sendMediaBlocking(
                context = appContext,
                channelCode = identity.channel.code,
                chatJid = chatJid,
                phoneOrHandle = identity.phoneOrHandle,
                rawTitle = identity.rawTitle,
                file = dst,
                filename = safeName,
                mimeType = mime,
                caption = caption,
            )
            if (!res.ok) {
                dst.delete()
                return false to res.error.ifBlank { "Attachment delivery unconfirmed" }
            }
            // Never offer to resend an accepted upload if writing local history fails.
            runCatching {
                RelayStore.recordOutgoingMessage(
                    context = appContext,
                    contactId = contactId,
                    channel = identity.channel,
                    conversationKey = identity.conversationKey,
                    body = bodyLabel,
                    kind = kind,
                    mediaPath = dst.absolutePath,
                )
            }.onFailure { Log.w(TAG, "Local attachment history update failed", it) }
            return true to null
        }

        // SMS attachments still require the system MMS app.
        return runCatching {
            val shareUri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", dst)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, shareUri)
                if (caption.isNotBlank()) putExtra(Intent.EXTRA_TEXT, caption.trim())
                if (identity.channel == RelayChannel.SMS && identity.phoneOrHandle.isNotBlank()) {
                    putExtra("address", identity.phoneOrHandle)
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                val targetPkg = identity.channel.packageName
                if (appContext.packageManager.getLaunchIntentForPackage(targetPkg) != null) {
                    setPackage(targetPkg)
                }
            }
            appContext.startActivity(sendIntent)
            true to null
        }.getOrElse { t ->
            false to (t.message ?: "Unable to share attachment")
        }
    }
}
