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
 * Mirrors outgoing WhatsApp, Telegram, and Signal texts from the backup gateway
 * (`GET /api/relay/messages`) into [RelayStore].
 */
object RelayTextSync {
    private const val TAG = "RelayTextSync"
    private const val SINCE_OVERLAP_SEC = 30L
    private const val BASE_BACKOFF_MS = 2_000L
    private const val MAX_BACKOFF_MS = 60_000L
    private const val PREFS_NAME = "relay_text_sync"
    private const val KEY_SINCE = "RelayTextSync.since.v2"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = AtomicBoolean(false)

    @Volatile
    private var consecutiveFailures = 0

    @Volatile
    private var nextRetryAfterMs = 0L

    data class RemoteMessage(
        val msgId: String,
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
        val reactionEmoji: String = "",
        val reactionTargetTs: Long = 0L,
        val reactionRemove: Boolean = false,
    )

    /** Triggers a background sync of outgoing WA/TG/SG text messages (with jitter). */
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
    fun parseMessagesJson(raw: String): List<RemoteMessage> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        return try {
            val arr = if (trimmed.startsWith("[")) {
                JSONArray(trimmed)
            } else {
                val root = JSONObject(trimmed)
                root.optJSONArray("messages") ?: root.optJSONArray("items") ?: JSONArray()
            }
            val out = ArrayList<RemoteMessage>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val rawTs = obj.optFlexibleLong("ts_unix")
                val rawChannel = obj.optNonNullString("channel").trim().uppercase().ifEmpty { "WA" }
                out.add(
                    RemoteMessage(
                        msgId = obj.optNonNullString("msg_id"),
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
                        editedTargetTs = obj.optFlexibleLong("edited_target_ts").let { if (it > 0L) normalizeToUnixSeconds(it) else 0L },
                        reactionEmoji = obj.optNonNullString("reaction_emoji"),
                        reactionTargetTs = obj.optFlexibleLong("reaction_target_ts").let { if (it > 0L) normalizeToUnixSeconds(it) else 0L },
                        reactionRemove = obj.optFlexibleBoolean("reaction_remove"),
                    )
                )
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /** Advances the `since` watermark as `(max ts_unix seen) - 5s`, never moving backwards. */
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
            // On manual refresh, look back up to 24h so any channel bridge that briefly lagged
            // behind another channel's watermark (e.g. Telegram catch-up after restart) backfills
            // missed outgoing messages cleanly (RelayStore deduplicates existing rows).
            val querySince = if (lookback24h && currentSince > 0L) {
                (currentSince - 86_400L).coerceAtLeast(0L)
            } else {
                currentSince
            }

            val messages = fetchMessages(config, querySince)
            if (messages == null) {
                val failures = ++consecutiveFailures
                nextRetryAfterMs = now() + backoffMs(failures)
                return
            }

            consecutiveFailures = 0
            nextRetryAfterMs = 0L

            var insertedAny = false
            var enrichedAny = false
            for (msg in messages) {
                if (msg.chatJid.isBlank() || msg.tsUnix <= 0L) continue
                val channel = when (msg.channel.uppercase()) {
                    "WA", "WHATSAPP" -> RelayChannel.WHATSAPP
                    "TG", "TELEGRAM" -> RelayChannel.TELEGRAM
                    "SG", "SIGNAL" -> RelayChannel.SIGNAL
                    "SMS", "MMS" -> RelayChannel.SMS
                    else -> RelayChannel.WHATSAPP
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
                    )
                    if (edited) enrichedAny = true
                } else if (msg.fromMe) {
                    val inserted = RelayStore.insertOutgoingMessage(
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
                    )
                    if (inserted) insertedAny = true
                } else if (msg.replyToText.isNotBlank()) {
                    val enriched = RelayStore.enrichIncomingReplyMetadata(
                        context = context,
                        channel = channel,
                        chatJid = msg.chatJid,
                        chatName = msg.chatName,
                        body = msg.text,
                        timestampMs = normalizeToEpochMs(msg.tsUnix),
                        replyToSender = msg.replyToSender,
                        replyToText = msg.replyToText,
                    )
                    if (enriched) enrichedAny = true
                }
            }
            if (insertedAny || enrichedAny) {
                RelayStore.notifyMessagesChanged()
                if (insertedAny) RelayMediaClient.syncPendingAsync(context)
            }

            val nextSince = computeNextSince(currentSince, messages)
            if (nextSince > currentSince) {
                prefs.edit().putLong(KEY_SINCE, nextSince).apply()
            }
            syncRemoteFavorites(context, config)
        } finally {
            inFlight.set(false)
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
                url = "${config.baseUrl}/api/relay/messages?since=$sinceUnix&limit=$RELAY_SYNC_LIST_LIMIT",
                token = config.token,
                acceptJson = true,
            )
            val code = conn.responseCode
            if (code !in 200..299) {
                Log.d(TAG, "list messages HTTP $code")
                return null
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            parseMessagesJson(body)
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
