package de.mm20.launcher2.ui.starship.relay

import android.content.Context
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Exact-key fallback for late uploads and previously downloaded JPEG posters. */
internal object RelayArchiveRetry {
    private val active = ConcurrentHashMap.newKeySet<Long>()
    private val nextTry = ConcurrentHashMap<Long, Long>()
    private const val MAX_BYTES = 64L * 1024 * 1024

    fun eligible(row: RelayMessage): Boolean {
        if (row.channel != RelayChannel.WHATSAPP || row.state == RelayAttachments.State.PURGED ||
            row.gatewayId.isNullOrBlank() || (row.mediaMsgId != null && row.mediaMsgId != row.gatewayId)
        ) return false
        if (row.ephemeral == RelayAttachments.Ephemeral.VIEW_ONCE)
            return row.state == RelayAttachments.State.PLACEHOLDER && row.mediaPath.isNullOrBlank()
        return row.kind == RelayAttachments.Kind.VIDEO
    }

    suspend fun fetch(context: Context, row: RelayMessage, manual: Boolean = false): File? =
        withContext(Dispatchers.IO) {
            if (!eligible(row) || !active.add(row.id)) return@withContext null
            try {
                val now = System.currentTimeMillis()
                if (!manual && now < (nextTry[row.id] ?: 0L)) return@withContext null
                val current = RelayStore.getMessageById(context, row.id) ?: return@withContext null
                if (!eligible(current) || current.gatewayId != row.gatewayId) return@withContext null
                val old = current.mediaPath?.let(::File)
                if (old != null && old.isFile && !old.isVideoPoster()) return@withContext old
                val config = RelayGateway.loadConfig(context) ?: return@withContext null
                nextTry[row.id] = now + if (now - row.timestamp < 60_000) 30_000 else 90_000
                val id = requireNotNull(row.gatewayId)
                val metadata = RelayMediaClient.fetchItems(config, row.timestamp / 1000 - 1)
                    ?.firstOrNull { it.msgId == id }
                if (metadata != null && metadata.state != "available") return@withContext null
                val encoded = URLEncoder.encode(id, "UTF-8").replace("+", "%20")
                val conn = RelayGateway.openGet("${config.baseUrl}/api/media-archive/items/$encoded/bytes", config.token)
                try {
                    conn.readTimeout = 45_000
                    if (conn.responseCode != 200 || conn.contentLengthLong !in 1..MAX_BYTES) return@withContext null
                    val mime = conn.contentType.orEmpty().lowercase()
                    if (!mime.startsWith("video/") &&
                        !(row.ephemeral == RelayAttachments.Ephemeral.VIEW_ONCE && mime.startsWith("image/") &&
                            !mime.contains("x-relay-kind=video"))) return@withContext null
                    val (sha, file) = conn.inputStream.use {
                        RelayMediaClient.writeAndVerifyAtomic(it, context.noBackupFilesDir, metadata?.sha256, conn.contentLengthLong)
                    } ?: return@withContext null
                    if (mime.startsWith("video/") && file.isVideoPoster()) return@withContext null
                    RelayStore.updateMediaState(context, row.id, RelayAttachments.State.AVAILABLE,
                        sha, file.absolutePath, id, RelayMediaClient.mimeToAttachmentKind(mime))
                    nextTry.remove(row.id)
                    file.takeIf { RelayStore.getMessageById(context, row.id)?.mediaPath == it.absolutePath }
                } finally {
                    conn.disconnect()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } finally {
                active.remove(row.id)
            }
        }
}
