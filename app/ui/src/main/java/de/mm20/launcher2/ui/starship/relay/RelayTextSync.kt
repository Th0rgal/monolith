package de.mm20.launcher2.ui.starship.relay

import android.content.Context
import android.util.Log
import de.mm20.launcher2.ui.starship.paloma.PalomaConfig
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Read-only sync client that mirrors the user's own outgoing WhatsApp text messages
 * from the backup-pipeline gateway into [RelayStore].
 *
 * Zero read receipts, zero mark-as-read, zero presence calls.
 */
object RelayTextSync {
    private const val TAG = "RelayTextSync"
    private const val DEFAULT_BASE_URL = "https://memory.thomas.md"
    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val JITTER_MIN_MS = 250L
    private const val JITTER_MAX_MS = 750L
    private const val LIST_LIMIT = 200
    private const val SINCE_OVERLAP_SEC = 5L
    private const val BASE_BACKOFF_MS = 2_000L
    private const val MAX_BACKOFF_MS = 60_000L
    private const val PREFS_NAME = "relay_text_sync"
    private const val KEY_SINCE = "RelayTextSync.since"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = AtomicBoolean(false)

    @Volatile
    private var consecutiveFailures = 0

    @Volatile
    private var nextRetryAfterMs = 0L

    data class RemoteMessage(
        val msgId: String,
        val chatJid: String,
        val sender: String,
        val text: String,
        val tsUnix: Long,
        val fromMe: Boolean,
    )

    /** Fire-and-forget sync for outgoing WhatsApp text messages. */
    fun syncAsync(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            runCatching { syncInternal(appContext) }
                .onFailure { Log.d(TAG, "sync error: ${it.javaClass.simpleName}") }
        }
    }

    /**
     * Parses the gateway response (top-level JSON array of message objects).
     * Tolerates missing/null fields and malformed payloads without throwing.
     */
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
                out.add(
                    RemoteMessage(
                        msgId = obj.optNonNullString("msg_id"),
                        chatJid = obj.optNonNullString("chat_jid"),
                        sender = obj.optNonNullString("sender"),
                        text = obj.optNonNullString("text"),
                        tsUnix = obj.optFlexibleLong("ts_unix"),
                        fromMe = obj.optFlexibleBoolean("from_me"),
                    )
                )
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /**
     * Advances the `since` watermark as `(max ts_unix seen) - 5s`, never moving backwards.
     */
    fun computeNextSince(currentSince: Long, messages: List<RemoteMessage>): Long {
        val maxTs = messages.maxOfOrNull { it.tsUnix } ?: 0L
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
        now: () -> Long = { System.currentTimeMillis() },
    ) {
        val secrets = PalomaConfig.load(context)
        val token = secrets.hindsightApiKey.ifBlank { secrets.orbrouterApiKey }.trim()
        if (token.isBlank()) return
        val baseUrl = secrets.hindsightUrl.ifBlank { DEFAULT_BASE_URL }.trimEnd('/')

        val nowMs = now()
        if (nowMs < nextRetryAfterMs) return
        if (!inFlight.compareAndSet(false, true)) return

        try {
            delay(Random.nextLong(JITTER_MIN_MS, JITTER_MAX_MS + 1L))

            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val currentSince = prefs.getLong(KEY_SINCE, 0L).coerceAtLeast(0L)

            val messages = fetchMessages(baseUrl, token, currentSince)
            if (messages == null) {
                val failures = ++consecutiveFailures
                nextRetryAfterMs = now() + backoffMs(failures)
                return
            }

            consecutiveFailures = 0
            nextRetryAfterMs = 0L

            for (msg in messages) {
                if (!msg.fromMe) continue
                if (msg.text.isBlank() || msg.chatJid.isBlank() || msg.tsUnix <= 0L) continue
                RelayStore.insertOutgoingMessage(
                    context = context,
                    channel = RelayChannel.WHATSAPP,
                    chatJid = msg.chatJid,
                    sender = msg.sender,
                    body = msg.text,
                    timestampMs = msg.tsUnix * 1000L,
                )
            }

            val nextSince = computeNextSince(currentSince, messages)
            if (nextSince > currentSince) {
                prefs.edit().putLong(KEY_SINCE, nextSince).apply()
            }
        } finally {
            inFlight.set(false)
        }
    }

    private fun fetchMessages(baseUrl: String, token: String, sinceUnix: Long): List<RemoteMessage>? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("$baseUrl/api/relay/messages?since=$sinceUnix&limit=$LIST_LIMIT")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/json")
            }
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

    private fun JSONObject.optNonNullString(key: String): String {
        return if (isNull(key)) "" else optString(key, "")
    }

    private fun JSONObject.optFlexibleLong(key: String): Long {
        if (isNull(key)) return 0L
        return when (val v = opt(key)) {
            is Number -> v.toLong()
            is String -> v.trim().toLongOrNull() ?: 0L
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
