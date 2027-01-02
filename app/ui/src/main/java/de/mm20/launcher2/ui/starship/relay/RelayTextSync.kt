package de.mm20.launcher2.ui.starship.relay

import android.content.Context
import android.util.Log
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Mirrors incoming and outgoing WhatsApp, Telegram, and Signal texts from the backup gateway
 * (`GET /api/relay/messages`) into [RelayStore].
 */
object RelayTextSync {
    private const val TAG = "RelayTextSync"
    // A missed view-once receipt appears after the bridge waits 30s for media.
    private const val SINCE_OVERLAP_SEC = 90L
    private const val BASE_BACKOFF_MS = 2_000L
    private const val MAX_BACKOFF_MS = 60_000L
    private const val PREFS_NAME = "relay_text_sync"
    // Replay recent history once for view-once receipts omitted by older gateways.
    private const val KEY_RECOVERED = "RelayTextSync.incoming.v3"
    private const val KEY_RECOVERY_CURSOR = "RelayTextSync.recoveryCursor.v3"
    private const val PAGE_SIZE = 500
    private const val KEY_SINCE = "RelayTextSync.since.v2"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = AtomicBoolean(false)

    @Volatile
    private var consecutiveFailures = 0

    @Volatile
    private var nextRetryAfterMs = 0L

    data class RemoteMessage(
        val msgId: String,
        val clientId: String = "",
        val channel: String = "WA",
        val chatJid: String,
        val chatPhone: String = "",
        val chatName: String = "",
        val sender: String,
        val text: String,
        val tsUnix: Long,
        val fromMe: Boolean,
        val replyToSender: String = "",
        val replyToText: String = "",
        val editedTargetTs: Long = 0L,
        val editedTargetId: String = "",
        val reactionEmoji: String = "",
        val reactionTargetTs: Long = 0L,
        val reactionRemove: Boolean = false,
        val reactionTargetId: String = "",
        val reactionTargetBody: String = "",
        val reactionTargetFromMe: Boolean? = null,
    )

    /** Triggers a background sync of incoming and outgoing WA/TG/SG text messages (with jitter). */
    fun syncAsync(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            runCatching { syncInternal(appContext, skipJitter = false, lookback24h = false) }
                .onFailure { Log.d(TAG, "sync error: ${it.javaClass.simpleName}") }
        }
    }

    /** Triggers a fast, zero-jitter incremental sync (used on resume, thread open, and foreground polling). */
    fun syncFastAsync(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            runCatching { syncInternal(appContext, skipJitter = true, lookback24h = false) }
                .onFailure { Log.d(TAG, "syncFast error: ${it.javaClass.simpleName}") }
        }
    }

    /** Triggers an immediate sync with 24h backfill lookback (used by manual refresh in the inbox UI). */
    fun syncNowAsync(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            runCatching { syncInternal(appContext, skipJitter = true, lookback24h = true) }
                .onFailure { Log.d(TAG, "syncNow error: ${it.javaClass.simpleName}") }
        }
    }

    /** Parses the gateway JSON response, tolerating missing fields and malformed payloads. */
    fun parseMessagesJson(raw: String): List<RemoteMessage> = parsePage(raw).orEmpty()

    internal fun parsePage(raw: String): List<RemoteMessage>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return try {
            val arr = if (trimmed.startsWith("[")) {
                JSONArray(trimmed)
            } else {
                val root = JSONObject(trimmed)
                root.optJSONArray("messages") ?: root.optJSONArray("items") ?: return null
            }
            val out = ArrayList<RemoteMessage>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val rawTs = obj.optFlexibleLong("ts_unix")
                val rawChannel = obj.optNonNullString("channel").trim().uppercase().ifEmpty { "WA" }
                out.add(
                    RemoteMessage(
                        msgId = obj.optNonNullString("msg_id"),
                        clientId = obj.optNonNullString("client_message_id"),
                        channel = rawChannel,
                        chatJid = obj.optNonNullString("chat_jid"),
                        chatPhone = obj.optNonNullString("chat_phone"),
                        chatName = obj.optNonNullString("chat_name"),
                        sender = obj.optNonNullString("sender"),
                        text = obj.optNonNullString("text"),
                        tsUnix = if (rawTs > 0L) normalizeToUnixSeconds(rawTs) else 0L,
                        fromMe = obj.optFlexibleBoolean("from_me"),
                        replyToSender = obj.optNonNullString("reply_to_sender"),
                        replyToText = obj.optNonNullString("reply_to_text"),
                        editedTargetId = obj.optNonNullString("edited_target_id"),
                        editedTargetTs = obj.optFlexibleLong("edited_target_ts").let { if (it > 0L) normalizeToUnixSeconds(it) else 0L },
                        reactionEmoji = obj.optNonNullString("reaction_emoji"),
                        reactionTargetTs = obj.optFlexibleLong("reaction_target_ts").let { if (it > 0L) normalizeToUnixSeconds(it) else 0L },
                        reactionRemove = obj.optFlexibleBoolean("reaction_remove"),
                        reactionTargetId = obj.optNonNullString("reaction_target_id"),
                        reactionTargetBody = obj.optNonNullString("reaction_target_body"),
                        reactionTargetFromMe = if (obj.has("reaction_target_from_me"))
                            obj.optFlexibleBoolean("reaction_target_from_me") else null,
                    )
                )
            }
            out
        } catch (_: Exception) {
            null
        }
    }

    /** Advances the `since` watermark as `(max ts_unix seen) - overlap`, never moving backwards. */
    fun computeNextSince(currentSince: Long, messages: List<RemoteMessage>): Long {
        val maxTs = messages.maxOfOrNull { normalizeToUnixSeconds(it.tsUnix) } ?: 0L
        if (maxTs <= 0L) return currentSince
        val candidate = (maxTs - SINCE_OVERLAP_SEC).coerceAtLeast(0L)
        return maxOf(currentSince, candidate)
    }

    private fun backoffMs(failures: Int): Long {
        val shift = (failures - 1).coerceIn(0, 5)
        return minOf(MAX_BACKOFF_MS, BASE_BACKOFF_MS shl shift)
    }

    private suspend fun syncInternal(
        context: Context,
        skipJitter: Boolean,
        lookback24h: Boolean,
        now: () -> Long = { System.currentTimeMillis() },
    ) {
        if (!lookback24h && now() < nextRetryAfterMs) return
        val config = RelayGateway.loadConfig(context) ?: return
        if (!inFlight.compareAndSet(false, true)) return

        try {
            if (!skipJitter) {
                RelayGateway.jitterDelay()
            }

            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val currentSince = prefs.getLong(KEY_SINCE, 0L).coerceAtLeast(0L)
            val nowSec = now() / 1000L
            val recovery = !prefs.getBoolean(KEY_RECOVERED, false)
            val since = when {
                recovery -> minOf(currentSince.takeIf { it > 0L } ?: nowSec, nowSec - 2 * 86_400L)
                lookback24h -> minOf(currentSince, nowSec - 86_400L)
                else -> currentSince
            }.coerceAtLeast(0L)

            val start = if (recovery) prefs.getLong(KEY_RECOVERY_CURSOR, since) else since
            val ok = drainPages(start, { fetchMessages(config, it) }) { page ->
                applyPage(context, page, nowSec)
                val next = computeNextSince(currentSince, page).coerceAtMost(nowSec)
                val progress = prefs.edit()
                if (next > currentSince) progress.putLong(KEY_SINCE, next)
                if (recovery) progress.putLong(KEY_RECOVERY_CURSOR, page.maxOf { it.tsUnix } - 1)
                progress.apply()
            }
            RelayHealth.report("texts", if (ok) null else "Message sync failed · retrying")
            if (!ok) {
                val failures = ++consecutiveFailures
                nextRetryAfterMs = now() + backoffMs(failures)
                return
            }
            if (recovery) prefs.edit().remove(KEY_RECOVERY_CURSOR).putBoolean(KEY_RECOVERED, true).apply()
            consecutiveFailures = 0
            nextRetryAfterMs = 0L
            runCatching { syncReads(context, config) }
                .onFailure { Log.d(TAG, "read sync deferred: ${it.javaClass.simpleName}") }
            syncRemoteFavorites(context, config)
        } finally {
            inFlight.set(false)
        }
    }

    // The gateway orders by (seconds, id) but accepts only an exclusive seconds cursor.
    // Re-read the last second across page boundaries. Never skip a saturated second.
    internal fun drainPages(
        since: Long,
        fetch: (Long) -> List<RemoteMessage>?,
        consume: (List<RemoteMessage>) -> Unit,
    ): Boolean {
        var cursor = since
        while (true) {
            val page = fetch(cursor) ?: return false
            if (page.isEmpty()) return true
            val latest = page.maxOf { it.tsUnix }
            consume(page)
            if (page.size < PAGE_SIZE) return true
            if (latest - 1 <= cursor) return false
            cursor = latest - 1
        }
    }

    internal fun applyPage(context: Context, messages: List<RemoteMessage>, nowSec: Long) {
        var insertedAny = false
        var enrichedAny = false
        val checkedPhones = mutableSetOf<Pair<RelayChannel, String>>()
        for (msg in messages) {
            if (msg.chatJid.isBlank() || msg.tsUnix <= 0L) continue
            val channel = when (msg.channel.uppercase()) {
                "WA", "WHATSAPP" -> RelayChannel.WHATSAPP
                "TG", "TELEGRAM" -> RelayChannel.TELEGRAM
                "SG", "SIGNAL" -> RelayChannel.SIGNAL
                "SMS", "MMS" -> RelayChannel.SMS
                else -> continue
            }
            if (isWhatsAppStatus(channel, msg.chatJid)) continue
            if (channel == RelayChannel.TELEGRAM && !msg.fromMe &&
                RelayStore.refreshTelegramTitle(context, msg.chatJid, msg.chatName, normalizeToEpochMs(msg.tsUnix))
            ) enrichedAny = true
            if (msg.chatPhone.isNotBlank() && checkedPhones.add(channel to msg.chatJid) &&
                RelayStore.fillChatPhone(context, channel, msg.chatJid, msg.chatPhone)
            ) enrichedAny = true
            if (!msg.fromMe && channel == RelayChannel.WHATSAPP && msg.msgId.startsWith("wa:call:")) {
                RelayStore.recordCall(context, channel, msg.chatName.ifBlank { msg.sender },
                    msg.chatPhone, msg.chatJid, msg.text.substringAfter(" "), normalizeToEpochMs(msg.tsUnix), msg.msgId)
                continue
            }
            if (msg.reactionEmoji.isNotBlank() && msg.reactionTargetTs > 0L) {
                val reacted = RelayStore.applyRemoteReaction(
                    context = context,
                    channel = channel,
                    chatJid = msg.chatJid,
                    chatName = msg.chatName,
                    sender = msg.sender,
                    fromMe = msg.fromMe,
                    emoji = msg.reactionEmoji,
                    targetTimestampMs = normalizeToEpochMs(msg.reactionTargetTs),
                    targetRemoteId = msg.reactionTargetId,
                    targetBody = msg.reactionTargetBody,
                    targetFromMe = msg.reactionTargetFromMe,
                    remove = msg.reactionRemove,
                    timestampMs = normalizeToEpochMs(msg.tsUnix),
                )
                if (reacted) enrichedAny = true
                continue
            }
            if (msg.text.isBlank() || msg.text.trim().equals("null", ignoreCase = true)) continue
            if (msg.editedTargetTs > 0L) {
                val edited = RelayStore.applyRemoteEdit(
                    context = context,
                    channel = channel,
                    chatJid = msg.chatJid,
                    chatPhone = msg.chatPhone,
                    chatName = msg.chatName,
                    fromMe = msg.fromMe,
                    newBody = msg.text,
                    editTimestampMs = normalizeToEpochMs(msg.tsUnix),
                    targetTimestampMs = normalizeToEpochMs(msg.editedTargetTs),
                    targetGatewayId = msg.editedTargetId,
                    editEventId = msg.msgId,
                )
                if (edited) enrichedAny = true
            } else if (msg.fromMe || channel != RelayChannel.SMS) {
                // SMS inbox rows come from Telephony. Other providers may omit or
                // collapse notifications, so the gateway must also supply inbound text.
                val inserted = RelayStore.insertSyncedMessage(
                    context = context,
                    channel = channel,
                    chatJid = msg.chatJid,
                    chatPhone = msg.chatPhone,
                    chatName = msg.chatName,
                    sender = msg.sender,
                    body = msg.text,
                    timestampMs = normalizeToEpochMs(msg.tsUnix),
                    replyToSender = msg.replyToSender,
                    replyToText = msg.replyToText,
                    refresh = false,
                    fromMe = msg.fromMe,
                    gatewayId = msg.msgId,
                    clientId = msg.clientId,
                    historical = msg.tsUnix < nowSec - 86_400L,
                )
                if (inserted) insertedAny = true
            }
        }
        if (insertedAny || enrichedAny) {
            RelayStore.notifyMessagesChanged()
            if (insertedAny) RelayMediaClient.syncPendingAsync(context)
        }
    }

    fun pushFavoriteAsync(
        context: Context,
        favKey: String,
        pinned: Boolean,
        channel: String = "",
        displayName: String = "",
        phoneDigits: String = "",
    ) {
        val appContext = context.applicationContext
        scope.launch {
            val config = RelayGateway.loadConfig(appContext) ?: return@launch
            var conn: HttpURLConnection? = null
            try {
                conn = (java.net.URI("${config.baseUrl}/api/relay/favorites").toURL().openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = RELAY_HTTP_CONNECT_TIMEOUT_MS
                    readTimeout = RELAY_HTTP_READ_TIMEOUT_MS
                    setRequestProperty("Authorization", "Bearer ${config.token}")
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                    doOutput = true
                }
                val payload = JSONObject().apply {
                    put("fav_key", favKey)
                    put("pinned", pinned)
                    put("channel", channel)
                    put("display_name", displayName)
                    put("phone_digits", phoneDigits)
                }
                java.io.OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
                conn.responseCode
            } catch (t: Throwable) {
                Log.d(TAG, "push favorite error: ${t.javaClass.simpleName}")
            } finally {
                conn?.disconnect()
            }
        }
    }

    private fun syncReads(context: Context, config: RelayGatewayConfig) {
        exchangeReads(RelayStore.readSyncRows(context), { body ->
            val conn = RelayGateway.openPost("${config.baseUrl}/api/relay/reads", config.token)
            try {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(body.toString()) }
                if (conn.responseCode != 200) return@exchangeReads null
                conn.inputStream.bufferedReader().use { JSONObject(it.readText()) }
            } finally {
                conn.disconnect()
            }
        }) { sent, matched -> RelayStore.applyReadSync(context, sent, matched) }
    }

    internal fun exchangeReads(
        rows: List<Pair<String, Boolean>>,
        post: (JSONObject) -> JSONObject?,
        apply: (List<String>, List<String>) -> Unit,
    ) {
        for (batch in rows.chunked(500)) {
            val sent = batch.filter { it.second }.map { it.first }
            val check = batch.filterNot { it.second }.map { it.first }
            val body = JSONObject().put("read", JSONArray(sent)).put("check", JSONArray(check))
            val result = post(body)?.optJSONArray("read") ?: return
            val matches = (0 until result.length()).map { result.getString(it) }.toSet()
            apply(sent, check.filter { it in matches })
        }
    }

    private fun syncRemoteFavorites(context: Context, config: RelayGatewayConfig) {
        var conn: HttpURLConnection? = null
        try {
            conn = RelayGateway.openGet(
                url = "${config.baseUrl}/api/relay/favorites",
                token = config.token,
                acceptJson = true,
            )
            if (conn.responseCode !in 200..299) return
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val arr = JSONObject(body).optJSONArray("favorites") ?: return
            val remoteKeys = HashSet<String>()
            val remoteNames = HashSet<String>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val fk = obj.optNonNullString("fav_key").trim().lowercase()
                val dn = obj.optNonNullString("display_name").trim().lowercase()
                if (fk.isNotEmpty()) remoteKeys.add(fk)
                if (dn.isNotEmpty()) remoteNames.add(dn)
                RelayStore.applyRemoteFavorite(
                    context = context,
                    favKey = fk,
                    displayName = obj.optNonNullString("display_name"),
                    phoneDigits = obj.optNonNullString("phone_digits"),
                    pinned = obj.optFlexibleBoolean("pinned"),
                )
            }
            // Backfill any locally pinned favorites from the phone that haven't been pushed yet
            for (desc in RelayStore.listPinnedFavoriteDescriptors()) {
                val fk = desc.favKey.trim().lowercase()
                val dn = desc.displayName.trim().lowercase()
                if (fk !in remoteKeys && (dn.isEmpty() || dn !in remoteNames)) {
                    pushFavoriteAsync(
                        context = context,
                        favKey = desc.favKey,
                        pinned = true,
                        channel = desc.channel,
                        displayName = desc.displayName,
                        phoneDigits = desc.phoneDigits,
                    )
                }
            }
        } catch (t: Throwable) {
            Log.d(TAG, "sync favorites error: ${t.javaClass.simpleName}")
        } finally {
            conn?.disconnect()
        }
    }

    private fun fetchMessages(config: RelayGatewayConfig, sinceUnix: Long): List<RemoteMessage>? {
        var conn: HttpURLConnection? = null
        return try {
            conn = RelayGateway.openGet(
                url = "${config.baseUrl}/api/relay/messages?since=$sinceUnix&limit=$PAGE_SIZE",
                token = config.token,
                acceptJson = true,
            )
            val code = conn.responseCode
            if (code !in 200..299) {
                Log.d(TAG, "list messages HTTP $code")
                return null
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            parsePage(body)
        } catch (t: Throwable) {
            Log.d(TAG, "list messages error: ${t.javaClass.simpleName}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun JSONObject.optFlexibleLong(key: String): Long {
        if (isNull(key)) return 0L
        return when (val v = opt(key)) {
            is Number -> v.toLong()
            is String -> v.trim().let { s -> s.toLongOrNull() ?: s.toDoubleOrNull()?.toLong() ?: 0L }
            else -> 0L
        }
    }

    private fun JSONObject.optFlexibleBoolean(key: String): Boolean {
        if (isNull(key)) return false
        return when (val v = opt(key)) {
            is Boolean -> v
            is Number -> v.toInt() != 0
            is String -> v.equals("true", ignoreCase = true) || v == "1"
            else -> false
        }
    }
}
