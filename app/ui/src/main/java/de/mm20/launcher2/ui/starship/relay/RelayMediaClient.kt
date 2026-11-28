package de.mm20.launcher2.ui.starship.relay

import android.content.Context
import android.util.Log
import de.mm20.launcher2.ui.starship.paloma.PalomaConfig
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Sync client that resolves Relay media placeholder rows against the authenticated
 * media recovery archive gateway and stores verified bytes in the app's no-backup dir.
 */
object RelayMediaClient {
    private const val TAG = "RelayMedia"
    private const val DEFAULT_BASE_URL = "https://memory.thomas.md"
    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val JITTER_MIN_MS = 250L
    private const val JITTER_MAX_MS = 750L
    private const val LIST_LIMIT = 200
    private const val MATCH_WINDOW_MS = 60_000L
    private const val MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L
    private const val MAX_ATTEMPTS = 3
    private const val MS_THRESHOLD = 100_000_000_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlightRowIds = ConcurrentHashMap.newKeySet<Long>()
    private val inFlightArchiveIds = ConcurrentHashMap.newKeySet<String>()
    private val attemptsByRowId = ConcurrentHashMap<Long, Int>()
    private val attemptsByArchiveId = ConcurrentHashMap<String, Int>()
    private val attemptLock = Any()
    private val tmpCounter = AtomicInteger(0)

    data class Item(
        val msgId: String,
        val chatJid: String,
        val senderJid: String,
        val tsUnix: Long,
        val mime: String,
        val size: Long,
        val sha256: String,
        val state: String,
        val updatedUnix: Long,
    )

    /** Fire-and-forget sync for all recent placeholder rows (e.g. after ingest). */
    fun syncPendingAsync(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            runCatching { syncInternal(appContext, contactId = null) }
                .onFailure { Log.d(TAG, "syncPending error: ${it.javaClass.simpleName}") }
        }
    }

    /** Fire-and-forget sync for a specific contact's placeholder rows (e.g. on thread open). */
    fun syncContactAsync(context: Context, contactId: Long) {
        val appContext = context.applicationContext
        scope.launch {
            runCatching { syncInternal(appContext, contactId = contactId) }
                .onFailure { Log.d(TAG, "syncContact error: ${it.javaClass.simpleName}") }
        }
    }

    /**
     * Pure correlation rule: strip everything from '@' (and companion ':device' suffix on JIDs),
     * keep digits, require last 8+ digits match against chat_jid or sender_jid, require
     * state == "available", skip items older than 7 days, require |itemTs*1000 - rowTs| <= 60_000,
     * and return the closest item by timestamp.
     *
     * [tsUnix] may be provided in unix seconds or epoch milliseconds; [now] defaults to current
     * epoch milliseconds and is injectable for deterministic tests.
     */
    fun match(
        chatOrSender: String,
        tsUnix: Long,
        items: List<Item>,
        now: () -> Long = { System.currentTimeMillis() },
    ): Item? {
        val localDigits = extractUserDigits(chatOrSender)
        if (localDigits.length < 8) return null

        val rowTsMs = normalizeToMs(tsUnix)
        val nowMs = normalizeToMs(now())

        var bestItem: Item? = null
        var bestDiffMs = Long.MAX_VALUE

        for (item in items) {
            if (item.state != "available") continue
            if (item.tsUnix <= 0L) continue

            val itemTsMs = item.tsUnix * 1000L
            if (nowMs - itemTsMs > MAX_AGE_MS) continue

            val diffMs = abs(itemTsMs - rowTsMs)
            if (diffMs > MATCH_WINDOW_MS) continue

            val chatDigits = extractUserDigits(item.chatJid)
            val senderDigits = extractUserDigits(item.senderJid)
            if (!digitsMatch(localDigits, chatDigits) && !digitsMatch(localDigits, senderDigits)) continue

            if (diffMs < bestDiffMs || (diffMs == bestDiffMs && bestItem != null && item.msgId < bestItem.msgId)) {
                bestDiffMs = diffMs
                bestItem = item
            }
        }
        return bestItem
    }

    fun extractUserDigits(raw: String): String {
        val beforeAt = raw.substringBefore('@')
        val userPart = if (raw.contains('@')) beforeAt.substringBefore(':') else beforeAt
        return userPart.filter { it.isDigit() }
    }

    fun digitsMatch(a: String, b: String): Boolean {
        if (a.length < 8 || b.length < 8) return false
        return a.takeLast(8) == b.takeLast(8)
    }

    fun sha256Hex(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256").digest(bytes).toHexLower()
    }

    fun verifySha256(actualHex: String, expectedHex: String?): Boolean {
        val expected = expectedHex?.trim().orEmpty()
        if (expected.isEmpty()) return true
        return actualHex.equals(expected, ignoreCase = true)
    }

    private fun normalizeToMs(ts: Long): Long {
        return if (ts >= MS_THRESHOLD) ts else ts * 1000L
    }

    private suspend fun syncInternal(
        context: Context,
        contactId: Long?,
        now: () -> Long = { System.currentTimeMillis() },
    ) {
        val secrets = PalomaConfig.load(context)
        val token = secrets.hindsightApiKey.ifBlank { secrets.orbrouterApiKey }.trim()
        if (token.isBlank()) return
        val baseUrl = secrets.hindsightUrl.ifBlank { DEFAULT_BASE_URL }.trimEnd('/')

        val nowMs = now()
        val placeholders = if (contactId != null) {
            RelayStore.placeholderMessages(context, contactId)
        } else {
            val latestTs = RelayStore.latestPlaceholderTimestampMs(context) ?: return
            if (nowMs - latestTs > MAX_AGE_MS) return
            RelayStore.placeholderMessages(context, null)
        }
        if (placeholders.isEmpty()) return

        val eligible = placeholders.filter { row ->
            nowMs - row.timestamp <= MAX_AGE_MS &&
                getRowAttempts(row.id) < MAX_ATTEMPTS &&
                !inFlightRowIds.contains(row.id)
        }
        if (eligible.isEmpty()) return

        val claimedRows = eligible.filter { inFlightRowIds.add(it.id) }
        if (claimedRows.isEmpty()) return

        try {
            delay(Random.nextLong(JITTER_MIN_MS, JITTER_MAX_MS + 1L))

            val oldestRowMs = claimedRows.minOf { it.timestamp }
            val sinceMs = maxOf(oldestRowMs - MATCH_WINDOW_MS, nowMs - MAX_AGE_MS)
            val sinceUnix = (sinceMs / 1000L).coerceAtLeast(0L)

            val items = fetchItems(baseUrl, token, sinceUnix)
            if (items == null) {
                claimedRows.forEach { incrementRowAttempts(it.id) }
                return
            }

            val usedArchiveIds = HashSet<String>()
            for (row in claimedRows) {
                val pool = items.filter {
                    it.msgId !in usedArchiveIds && getArchiveAttempts(it.msgId) < MAX_ATTEMPTS
                }
                val matched = match(row.conversationKey, row.timestamp, pool, now)
                    ?: match(row.sender, row.timestamp, pool, now)

                if (matched == null) {
                    incrementRowAttempts(row.id)
                    continue
                }

                if (!inFlightArchiveIds.add(matched.msgId)) {
                    continue
                }

                try {
                    val stored = downloadAndVerify(context, baseUrl, token, matched)
                    if (stored == null) {
                        incrementRowAttempts(row.id)
                        incrementArchiveAttempts(matched.msgId)
                    } else {
                        val (sha256, path) = stored
                        usedArchiveIds.add(matched.msgId)
                        RelayStore.updateMediaState(context, row.id, "available", sha256, path)
                        attemptsByRowId.remove(row.id)
                        attemptsByArchiveId.remove(matched.msgId)
                    }
                } finally {
                    inFlightArchiveIds.remove(matched.msgId)
                }
            }
        } finally {
            claimedRows.forEach { inFlightRowIds.remove(it.id) }
        }
    }

    private fun fetchItems(baseUrl: String, token: String, sinceUnix: Long): List<Item>? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("$baseUrl/api/media-archive/items?since=$sinceUnix&limit=$LIST_LIMIT")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                Log.d(TAG, "list items HTTP $code")
                return null
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            parseItemsJson(body)
        } catch (t: Throwable) {
            Log.d(TAG, "list items error: ${t.javaClass.simpleName}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun parseItemsJson(raw: String): List<Item> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val arr = if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
        } else {
            JSONObject(trimmed).optJSONArray("items") ?: JSONArray()
        }
        val out = ArrayList<Item>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val msgId = obj.optNonNullString("msg_id")
            if (msgId.isBlank()) continue
            out.add(
                Item(
                    msgId = msgId,
                    chatJid = obj.optNonNullString("chat_jid"),
                    senderJid = obj.optNonNullString("sender_jid"),
                    tsUnix = obj.optLong("ts_unix", 0L),
                    mime = obj.optNonNullString("mime"),
                    size = obj.optLong("size", 0L),
                    sha256 = obj.optNonNullString("sha256"),
                    state = obj.optNonNullString("state"),
                    updatedUnix = obj.optLong("updated_unix", 0L),
                )
            )
        }
        return out
    }

    fun writeAndVerifyAtomic(
        input: InputStream,
        targetDir: File,
        expectedSha256: String?,
    ): Pair<String, File>? {
        if (!targetDir.exists()) targetDir.mkdirs()
        val tmpFile = File(targetDir, ".relay_tmp_${System.nanoTime()}_${tmpCounter.incrementAndGet()}")
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            var totalBytes = 0L
            FileOutputStream(tmpFile).use { output ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                    output.write(buf, 0, n)
                    totalBytes += n
                }
                output.fd.sync()
            }
            if (totalBytes <= 0L) {
                tmpFile.delete()
                return null
            }

            val computedSha = digest.digest().toHexLower()
            if (!verifySha256(computedSha, expectedSha256)) {
                tmpFile.delete()
                return null
            }

            val finalFile = File(targetDir, computedSha)
            val renamed = if (tmpFile.renameTo(finalFile)) {
                true
            } else if (finalFile.exists() && finalFile.delete()) {
                tmpFile.renameTo(finalFile)
            } else {
                false
            }
            if (!renamed) {
                tmpFile.delete()
                return null
            }
            computedSha to finalFile
        } catch (_: Throwable) {
            tmpFile.delete()
            null
        }
    }

    private fun downloadAndVerify(
        context: Context,
        baseUrl: String,
        token: String,
        item: Item,
    ): Pair<String, String>? {
        val targetDir = context.noBackupFilesDir ?: return null
        val encodedId = URLEncoder.encode(item.msgId, "UTF-8").replace("+", "%20")
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("$baseUrl/api/media-archive/items/$encodedId/bytes")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Authorization", "Bearer $token")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                Log.d(TAG, "download msg_id=${item.msgId} HTTP $code")
                return null
            }

            val stored = conn.inputStream.use { input ->
                writeAndVerifyAtomic(input, targetDir, item.sha256)
            }
            if (stored == null) {
                Log.d(TAG, "verify/store failed msg_id=${item.msgId}")
                return null
            }
            val (computedSha, finalFile) = stored
            Log.d(TAG, "synced msg_id=${item.msgId} sha=${computedSha.take(12)}")
            computedSha to finalFile.absolutePath
        } catch (t: Throwable) {
            Log.d(TAG, "download error msg_id=${item.msgId} err=${t.javaClass.simpleName}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun getRowAttempts(rowId: Long): Int = synchronized(attemptLock) {
        attemptsByRowId[rowId] ?: 0
    }

    private fun incrementRowAttempts(rowId: Long) = synchronized(attemptLock) {
        attemptsByRowId[rowId] = (attemptsByRowId[rowId] ?: 0) + 1
    }

    private fun getArchiveAttempts(archiveMsgId: String): Int = synchronized(attemptLock) {
        attemptsByArchiveId[archiveMsgId] ?: 0
    }

    private fun incrementArchiveAttempts(archiveMsgId: String) = synchronized(attemptLock) {
        attemptsByArchiveId[archiveMsgId] = (attemptsByArchiveId[archiveMsgId] ?: 0) + 1
    }

    private fun JSONObject.optNonNullString(key: String): String {
        return if (isNull(key)) "" else optString(key, "")
    }

    private fun ByteArray.toHexLower(): String {
        val hex = CharArray(size * 2)
        val digits = "0123456789abcdef"
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            hex[i * 2] = digits[v ushr 4]
            hex[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(hex)
    }
}
