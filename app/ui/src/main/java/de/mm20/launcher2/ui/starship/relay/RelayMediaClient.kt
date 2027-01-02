package de.mm20.launcher2.ui.starship.relay

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Syncs media attachment placeholders from the backup gateway into the app's no-backup directory,
 * and supports remote purge of archived blobs.
 */
object RelayMediaClient {
    private const val TAG = "RelayMedia"
    private const val MATCH_WINDOW_MS = 60_000L
    private const val CAPTION_MATCH_WINDOW_MS = 10_000L
    private const val MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L
    private const val CACHE_MAX_BYTES = 150L * 1024L * 1024L
    private const val CACHE_MAX_FILE_AGE_MS = 30L * 24L * 60L * 60L * 1000L
    private const val MAX_ATTEMPTS = 3
    private val SHA256_FILENAME_REGEX = Regex("^[0-9a-f]{64}(\\.[a-z0-9]{1,6})?$")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlightRowIds = ConcurrentHashMap.newKeySet<Long>()
    private val inFlightArchiveIds = ConcurrentHashMap.newKeySet<String>()
    private val attemptsByRowId = HashMap<Long, Int>()
    private val attemptsByArchiveId = HashMap<String, Int>()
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

    /** Syncs all recent media placeholder rows in the background. */
    fun syncPendingAsync(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            runCatching { syncInternal(appContext, contactId = null) }
                .onFailure { Log.d(TAG, "syncPending error: ${it.javaClass.simpleName}") }
        }
    }

    /** Syncs media placeholder rows for [contactId] in the background. */
    fun syncContactAsync(context: Context, contactId: Long) {
        val appContext = context.applicationContext
        scope.launch {
            runCatching { syncInternal(appContext, contactId = contactId) }
                .onFailure { Log.d(TAG, "syncContact error: ${it.javaClass.simpleName}") }
        }
    }

    /** Requests remote deletion of an archived media blob on the gateway (best-effort). */
    fun purgeRemoteAsync(context: Context, archiveMsgId: String) {
        val cleanId = archiveMsgId.trim()
        if (cleanId.isEmpty()) return
        val appContext = context.applicationContext
        scope.launch {
            val config = RelayGateway.loadConfig(appContext) ?: return@launch
            var conn: HttpURLConnection? = null
            try {
                val encodedId = URLEncoder.encode(cleanId, "UTF-8").replace("+", "%20")
                conn = RelayGateway.openPost(
                    url = "${config.baseUrl}/api/media-archive/items/$encodedId/purge",
                    token = config.token,
                )
                val code = conn.responseCode
                Log.d(TAG, "remote purge msg_id=$cleanId HTTP $code")
            } catch (t: Throwable) {
                Log.d(TAG, "remote purge error msg_id=$cleanId err=${t.javaClass.simpleName}")
            } finally {
                conn?.disconnect()
            }
        }
    }

    /**
     * Matches a unified inbox attachment placeholder row against available gateway items using
     * the preferred identifier path, in order:
     * 1. Exact JID / LID / Telegram chat ID match against `chat_jid` or `sender_jid`, OR
     * 2. Trailing 8 digits match against `chat_jid` or `sender_jid`,
     * within the 7-day max age and ±60 s timestamp window.
     *
     * When every identifier lookup fails (for example, channels using opaque conversation
     * handles), callers fall back to [matchByTime], which matches only when a single available
     * candidate falls within the same timestamp window.
     */
    fun match(
        chatOrSender: String,
        tsUnix: Long,
        items: List<Item>,
        now: () -> Long = { System.currentTimeMillis() },
        windowMs: Long = MATCH_WINDOW_MS,
    ): Item? {
        val trimmedKey = chatOrSender.trim()
        if (trimmedKey.isEmpty() || looksLikeBase64Hash(trimmedKey)) return null
        val localDigits = extractUserDigits(trimmedKey)
        val hasExactJid = trimmedKey.contains('@') ||
            trimmedKey.startsWith("tg:", ignoreCase = true) ||
            trimmedKey.startsWith("sg:", ignoreCase = true) ||
            trimmedKey.startsWith("group:", ignoreCase = true)
        val localTgId = extractTelegramChatId(trimmedKey)
        if (!hasExactJid && localTgId == null && localDigits.length < RELAY_MIN_MATCH_DIGITS) return null

        val rowTsMs = normalizeToEpochMs(tsUnix)
        val nowMs = normalizeToEpochMs(now())

        var bestItem: Item? = null
        var bestDiffMs = Long.MAX_VALUE

        for (item in items) {
            if (item.state != "available" || item.tsUnix <= 0L) continue
            if (item.chatJid.trim().equals(WA_STATUS_JID, ignoreCase = true)) continue

            val itemTsMs = normalizeToEpochMs(item.tsUnix)
            if (nowMs - itemTsMs > MAX_AGE_MS) continue

            val diffMs = abs(itemTsMs - rowTsMs)
            if (diffMs > windowMs) continue

            val exactMatch = hasExactJid && (
                trimmedKey.equals(item.chatJid, ignoreCase = true) ||
                    trimmedKey.equals(item.senderJid, ignoreCase = true)
                )
            val tgMatch = localTgId != null && (
                extractTelegramChatId(item.chatJid) == localTgId ||
                    extractTelegramChatId(item.senderJid) == localTgId
                )
            val chatDigits = extractUserDigits(item.chatJid)
            val senderDigits = extractUserDigits(item.senderJid)
            val digitsOk = localDigits.length >= RELAY_MIN_MATCH_DIGITS && (
                digitsMatch(localDigits, chatDigits) || digitsMatch(localDigits, senderDigits)
                )
            if (!exactMatch && !tgMatch && !digitsOk) continue

            if (diffMs < bestDiffMs || (diffMs == bestDiffMs && bestItem != null && item.msgId < bestItem.msgId)) {
                bestDiffMs = diffMs
                bestItem = item
            }
        }
        return bestItem
    }

    /**
     * Conservative time-window fallback for unified inbox attachment matching when digit-based
     * lookups in [match] find no candidate. Returns the sole available item within the 7-day max
     * age and ±60 s window of [tsUnix], or `null` if zero or multiple candidates match.
     */
    fun matchByTime(
        tsUnix: Long,
        items: List<Item>,
        now: () -> Long = { System.currentTimeMillis() },
    ): Item? {
        if (tsUnix <= 0L) return null

        val rowTsMs = normalizeToEpochMs(tsUnix)
        val nowMs = normalizeToEpochMs(now())

        var uniqueMatch: Item? = null
        for (item in items) {
            if (item.state != "available" || item.tsUnix <= 0L) continue
            if (item.chatJid.trim().equals(WA_STATUS_JID, ignoreCase = true)) continue

            val itemTsMs = normalizeToEpochMs(item.tsUnix)
            if (nowMs - itemTsMs > MAX_AGE_MS) continue

            if (abs(itemTsMs - rowTsMs) > MATCH_WINDOW_MS) continue

            if (uniqueMatch != null) return null
            uniqueMatch = item
        }
        return uniqueMatch
    }

    fun extractUserDigits(raw: String): String = normalizePhoneDigits(raw)

    fun digitsMatch(a: String, b: String): Boolean = phoneDigitsMatch(a, b)

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHexLower()

    fun verifySha256(actualHex: String, expectedHex: String?): Boolean {
        val expected = expectedHex?.trim().orEmpty()
        return expected.isEmpty() || actualHex.equals(expected, ignoreCase = true)
    }

    private fun RelayMessage.exactViewOnce() =
        channel == RelayChannel.WHATSAPP && ephemeral == RelayAttachments.Ephemeral.VIEW_ONCE

    internal fun canAttachArchive(row: RelayMessage, id: String, reserved: Set<String>): Boolean =
        when {
            row.exactViewOnce() -> id.isNotBlank() && id == row.gatewayId
            row.channel == RelayChannel.WHATSAPP && row.kind == RelayAttachments.Kind.VIDEO &&
                !row.gatewayId.isNullOrBlank() -> id == row.gatewayId && id !in reserved
            else -> id !in reserved
        }

    private suspend fun syncInternal(
        context: Context,
        contactId: Long?,
        now: () -> Long = { System.currentTimeMillis() },
    ) {
        val config = RelayGateway.loadConfig(context) ?: return

        val nowMs = now()
        val minTsMs = (nowMs - MAX_AGE_MS).coerceAtLeast(0L)
        val candidates = RelayStore.recentMediaCandidateMessages(
            context = context,
            contactId = contactId,
            sinceMs = minTsMs,
            limit = if (contactId != null) 80 else 120,
        )
        // An upload may arrive after the receipt, or fall outside the newest archive page.
        // Retry by provider ID independently of the fuzzy matcher's attempt budget.
        candidates.asSequence().filter { it.exactViewOnce() && RelayArchiveRetry.eligible(it) }
            .take(4).forEach { row ->
                scope.launch {
                    if (RelayArchiveRetry.fetch(context, row) == null && nowMs - row.timestamp < 60_000) {
                        kotlinx.coroutines.delay(35_000)
                        RelayArchiveRetry.fetch(context, row)
                    }
                }
            }
        if (candidates.isEmpty()) return

        // Do not let a nearby caption or another placeholder claim a private preview.
        val reserved = RelayStore.viewOnceArchiveIds(context, minTsMs)
        val claimedRows = candidates.filterNot { it.exactViewOnce() }.filter { row ->
            val maxAttemptsForRow = if (contactId != null) MAX_ATTEMPTS + 2 else MAX_ATTEMPTS
            nowMs - row.timestamp <= MAX_AGE_MS &&
                (row.state != RelayAttachments.State.PLACEHOLDER || getRowAttempts(row.id) < maxAttemptsForRow) &&
                inFlightRowIds.add(row.id)
        }
        if (claimedRows.isEmpty()) return

        try {
            RelayGateway.jitterDelay()

            val oldestRowMs = claimedRows.minOf { it.timestamp }
            val sinceMs = maxOf(oldestRowMs - MATCH_WINDOW_MS, minTsMs)
            val sinceUnix = (sinceMs / 1000L).coerceAtLeast(0L)

            val items = fetchItems(config, sinceUnix)
            if (items == null) {
                claimedRows.filter { it.state == RelayAttachments.State.PLACEHOLDER }.forEach { incrementRowAttempts(it.id) }
                return
            }
            val availableItems = items.filter { it.state == "available" }
            if (availableItems.isEmpty()) return

            val usedArchiveIds = HashSet<String>()
            val identitiesCache = HashMap<Long, List<RelayIdentity>>()

            // Match explicit placeholders first (wider ±60s window), then captioned text rows (tight ±10s window)
            val orderedRows = claimedRows.sortedBy { if (it.state == RelayAttachments.State.PLACEHOLDER) 0 else 1 }
            for (row in orderedRows) {
                val pool = availableItems.filter {
                    row.acceptsTelegramMedia(it.msgId, it.tsUnix, row.gatewayId) &&
                        canAttachArchive(row, it.msgId, reserved) &&
                        it.msgId !in usedArchiveIds && getArchiveAttempts(it.msgId) < MAX_ATTEMPTS
                }
                if (pool.isEmpty()) continue

                val identities = identitiesCache.getOrPut(row.contactId) {
                    RelayStore.getIdentitiesForContact(context, row.contactId)
                }
                val candidateKeys = buildList {
                    for (id in identities) {
                        if (id.externalKey.isNotBlank()) add(id.externalKey)
                        if (id.phoneOrHandle.isNotBlank()) add(id.phoneOrHandle)
                        if (id.conversationKey.isNotBlank()) add(id.conversationKey)
                    }
                    add(row.conversationKey)
                    add(row.sender)
                }.distinct()

                val windowMs = if (row.state == RelayAttachments.State.PLACEHOLDER) {
                    MATCH_WINDOW_MS
                } else {
                    CAPTION_MATCH_WINDOW_MS
                }
                val matched = pool.firstOrNull { row.channel == RelayChannel.WHATSAPP && it.msgId == row.gatewayId }
                    ?: candidateKeys.firstNotNullOfOrNull { key ->
                    match(key, row.timestamp, pool, now, windowMs = windowMs)
                } ?: if (row.state == RelayAttachments.State.PLACEHOLDER) {
                    matchByTime(row.timestamp, pool, now)
                } else {
                    null
                }

                if (matched == null) {
                    if (row.state == RelayAttachments.State.PLACEHOLDER) {
                        incrementRowAttempts(row.id)
                    }
                    continue
                }

                if (!inFlightArchiveIds.add(matched.msgId)) continue

                try {
                    val stored = downloadAndVerify(context, config, matched)
                    if (stored == null) {
                        incrementRowAttempts(row.id)
                        incrementArchiveAttempts(matched.msgId)
                    } else {
                        val (sha256, path) = stored
                        usedArchiveIds.add(matched.msgId)
                        RelayStore.updateMediaState(
                            context = context,
                            msgId = row.id,
                            state = RelayAttachments.State.AVAILABLE,
                            sha256 = sha256,
                            path = path,
                            mediaMsgId = matched.msgId,
                            kind = mimeToAttachmentKind(matched.mime),
                        )
                        clearAttempts(row.id, matched.msgId)
                        if (!row.isOutgoing && !row.isReadLocally && row.ephemeral != RelayAttachments.Ephemeral.VIEW_ONCE) {
                            RelayNotificationPoster.refreshIfActive(context, row.contactId)
                        }
                    }
                } finally {
                    inFlightArchiveIds.remove(matched.msgId)
                }
            }
        } finally {
            claimedRows.forEach { inFlightRowIds.remove(it.id) }
        }
    }

    internal fun mimeToAttachmentKind(mime: String): RelayAttachments.Kind {
        val m = mime.lowercase()
        return when {
            m.contains("x-relay-kind=video") -> RelayAttachments.Kind.VIDEO
            m.startsWith("video/") -> RelayAttachments.Kind.VIDEO
            m.startsWith("audio/") -> RelayAttachments.Kind.AUDIO
            m.startsWith("image/") || m.isBlank() -> RelayAttachments.Kind.IMAGE
            else -> RelayAttachments.Kind.DOCUMENT
        }
    }

    /**
     * Bounds local Relay media cache size (150 MB) and age (30 days) in the background.
     * Strictly touches only SHA-256 Relay media files and stale `.relay_tmp_*` files, never
     * touching WorkManager DBs or files referenced by recent messages / active view-once rows.
     */
    fun pruneMediaCacheAsync(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            runCatching { pruneMediaCacheInternal(appContext) }
                .onFailure { Log.d(TAG, "cache prune error: ${it.javaClass.simpleName}") }
        }
    }

    private fun pruneMediaCacheInternal(context: Context) {
        val nowMs = System.currentTimeMillis()
        val protectedPaths = RelayStore.getProtectedMediaPaths(context)
        val dirs = listOfNotNull(
            context.noBackupFilesDir,
            File(context.filesDir, "relay_media").takeIf { it.isDirectory },
        )
        val candidates = mutableListOf<File>()
        for (dir in dirs) {
            val files = dir.listFiles() ?: continue
            for (f in files) {
                if (!f.isFile) continue
                val name = f.name
                if (name.startsWith(".relay_tmp_") && nowMs - f.lastModified() > 3_600_000L) {
                    f.delete()
                    continue
                }
                if (!SHA256_FILENAME_REGEX.matches(name)) continue
                candidates.add(f)
            }
        }
        if (candidates.isEmpty()) return

        // Delete expired unreferenced blobs first
        val remaining = mutableListOf<File>()
        for (f in candidates) {
            val path = f.absolutePath
            if (path !in protectedPaths && nowMs - f.lastModified() > CACHE_MAX_FILE_AGE_MS) {
                f.delete()
            } else {
                remaining.add(f)
            }
        }

        // Enforce 150 MB LRU cap on remaining unreferenced blobs
        var totalBytes = remaining.sumOf { it.length() }
        if (totalBytes > CACHE_MAX_BYTES) {
            val evictable = remaining
                .filter { it.absolutePath !in protectedPaths }
                .sortedBy { it.lastModified() }
            for (f in evictable) {
                if (totalBytes <= CACHE_MAX_BYTES) break
                val sz = f.length()
                if (f.delete()) totalBytes -= sz
            }
        }
    }

    internal fun fetchItems(config: RelayGatewayConfig, sinceUnix: Long): List<Item>? {
        var conn: HttpURLConnection? = null
        return try {
            conn = RelayGateway.openGet(
                url = "${config.baseUrl}/api/media-archive/items?since=$sinceUnix&limit=$RELAY_SYNC_LIST_LIMIT",
                token = config.token,
                acceptJson = true,
            )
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
        expectedBytes: Long? = null,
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
                    if (expectedBytes != null && totalBytes + n > expectedBytes) throw java.io.IOException("Excess media bytes")
                    digest.update(buf, 0, n)
                    output.write(buf, 0, n)
                    totalBytes += n
                }
                output.fd.sync()
            }
            if (totalBytes <= 0L || (expectedBytes != null && totalBytes != expectedBytes)) {
                tmpFile.delete()
                return null
            }

            val computedSha = digest.digest().toHexLower()
            if (!verifySha256(computedSha, expectedSha256)) {
                tmpFile.delete()
                return null
            }

            val finalFile = File(targetDir, computedSha)
            val renamed = tmpFile.renameTo(finalFile) ||
                (finalFile.exists() && finalFile.delete() && tmpFile.renameTo(finalFile))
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
        config: RelayGatewayConfig,
        item: Item,
    ): Pair<String, String>? {
        val targetDir = context.noBackupFilesDir ?: return null
        val encodedId = URLEncoder.encode(item.msgId, "UTF-8").replace("+", "%20")
        var conn: HttpURLConnection? = null
        return try {
            conn = RelayGateway.openGet(
                url = "${config.baseUrl}/api/media-archive/items/$encodedId/bytes",
                token = config.token,
            )
            if (item.mime.startsWith("video/")) conn.readTimeout = 45_000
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

    private fun clearAttempts(rowId: Long, archiveMsgId: String) = synchronized(attemptLock) {
        attemptsByRowId.remove(rowId)
        attemptsByArchiveId.remove(archiveMsgId)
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
