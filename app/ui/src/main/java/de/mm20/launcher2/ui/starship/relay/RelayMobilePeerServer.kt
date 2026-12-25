package de.mm20.launcher2.ui.starship.relay

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/**
 * Authenticated peer-to-peer Relay bridge running on the mobile device (loopback `127.0.0.1:8766`
 * for `adb forward` / SideSystem + WireGuard `wg*` / `lean-mesh` interfaces such as `razr.mesh`).
 *
 * Allows Relay Desktop (`relay-locald` on `m2air`) to directly sync incoming/outgoing SMS and
 * send cellular SMS via Android's [SmsManager] with zero cloud latency whenever the phone is
 * connected on the mesh or USB, complementing the store-and-forward `/api/relay/sms/outbox` path
 * on `spark-memory`.
 */
object RelayMobilePeerServer {
    const val PORT = 8766
    private const val TAG = "RelayMobilePeer"
    private const val MAX_BODY_BYTES = 256 * 1024
    private const val PREFS_DEDUP = "relay_sms_dedup"
    private const val KEY_DEDUP_IDS = "sent_client_msg_ids"
    private const val MAX_DEDUP_RING = 256

    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "relay-mobile-peer").apply { isDaemon = true }
    }
    private val sendLock = Any()

    @Volatile private var appContext: Context? = null
    @Volatile private var loopbackSocket: ServerSocket? = null
    private val meshSockets = LinkedHashMap<String, ServerSocket>()
    @Volatile private var started = false

    fun currentMeshUrl(): String {
        synchronized(this) {
            val hosts = meshSockets.keys.toList()
            val preferred = hosts.firstOrNull { it.startsWith("10.88.50.") }
                ?: hosts.firstOrNull { it.startsWith("10.88.") }
                ?: hosts.firstOrNull { it.startsWith("192.168.") }
                ?: hosts.firstOrNull()
            return if (!preferred.isNullOrBlank()) "http://$preferred:$PORT" else ""
        }
    }

    fun ensureStarted(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        synchronized(this) {
            if (!started) {
                try {
                    val ss = ServerSocket(PORT, 16, InetAddress.getByName("127.0.0.1"))
                    loopbackSocket = ss
                    pool.execute { acceptLoop(ss) }
                    started = true
                } catch (t: Throwable) {
                    Log.w(TAG, "loopback bind failed: ${t.message}")
                }
            }
            refreshMeshListener()
        }
        RelaySmsSync.startPeriodicBridgeLoop(ctx)
    }

    fun refreshMeshListener() {
        synchronized(this) {
            val discovered = discoverPrivatePeerAddresses()
            val wantedHosts = discovered.mapNotNull { it.hostAddress?.takeIf(String::isNotBlank) }.toSet()

            // Close sockets whose interface disappeared
            val stale = meshSockets.keys.filter { it !in wantedHosts }
            for (h in stale) {
                runCatching { meshSockets.remove(h)?.close() }
            }

            // Bind newly active WireGuard / LAN / USB-tether IPv4 interfaces (excluding cellular)
            for (addr in discovered) {
                val host = addr.hostAddress.orEmpty()
                if (host.isBlank() || host == "127.0.0.1") continue
                val existing = meshSockets[host]
                if (existing != null && !existing.isClosed) continue
                runCatching { existing?.close() }
                try {
                    val ss = ServerSocket(PORT, 16, addr)
                    meshSockets[host] = ss
                    pool.execute { acceptLoop(ss) }
                } catch (t: Throwable) {
                    Log.d(TAG, "peer bind ($host:$PORT) skipped: ${t.message}")
                }
            }
        }
    }

    private fun discoverPrivatePeerAddresses(): List<InetAddress> {
        return try {
            val out = ArrayList<InetAddress>()
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (ni in ifaces) {
                val n = ni.name.lowercase()
                if (!ni.isUp || ni.isLoopback) continue
                // Never bind cellular WAN interfaces (rmnet*, ccmni*, pdp*)
                if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("pdp")) continue
                val isMeshOrLan = n.contains("mesh") ||
                    n.startsWith("wg") ||
                    n.startsWith("tun") ||
                    n.startsWith("wlan") ||
                    n.startsWith("rndis") ||
                    n.startsWith("ncm") ||
                    n.startsWith("usb")
                if (!isMeshOrLan) continue
                for (ia in ni.inetAddresses.toList()) {
                    if (ia is Inet4Address && !ia.isLoopbackAddress && ia.isSiteLocalAddress) {
                        out.add(ia)
                    }
                }
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    internal fun constantTimeBearerMatches(authHeader: String?, expectedToken: String): Boolean {
        val cleanExpected = expectedToken.trim()
        if (cleanExpected.isEmpty() || authHeader.isNullOrBlank()) return false
        if (!authHeader.startsWith("Bearer ", ignoreCase = true)) return false
        val provided = authHeader.substring(7).trim()
        if (provided.isEmpty()) return false
        return MessageDigest.isEqual(
            provided.toByteArray(Charsets.UTF_8),
            cleanExpected.toByteArray(Charsets.UTF_8),
        )
    }

    /** Pure ring-buffer deduplicator for `client_msg_id` / `outbox_id` so cellular SMS never double-sends. */
    internal fun recordIdempotentKey(existingCsv: String, newKey: String, maxEntries: Int = MAX_DEDUP_RING): Pair<Boolean, String> {
        val clean = newKey.trim()
        if (clean.isEmpty()) return false to existingCsv
        val items = existingCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (clean in items) return true to existingCsv
        val updated = (items + clean).takeLast(maxEntries)
        return false to updated.joinToString(",")
    }

    /** Sends a cellular SMS idempotently (safe across retries from either direct peer or gateway outbox). */
    fun sendCellularSmsIdempotent(
        context: Context,
        toPhone: String,
        chatName: String,
        text: String,
        idempotencyKey: String,
    ): Pair<Boolean, String> {
        val cleanPhone = toPhone.trim()
        val cleanText = text.trim()
        if (cleanPhone.isEmpty() || cleanText.isEmpty()) {
            return false to "Phone number and message text are required"
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            return false to "SEND_SMS permission not granted on mobile"
        }
        synchronized(sendLock) {
            val prefs = context.getSharedPreferences(PREFS_DEDUP, Context.MODE_PRIVATE)
            if (idempotencyKey.isNotBlank()) {
                val (alreadySent, nextCsv) = recordIdempotentKey(
                    prefs.getString(KEY_DEDUP_IDS, "").orEmpty(),
                    idempotencyKey,
                )
                if (alreadySent) {
                    return true to "already_sent"
                }
                val pending = "sending:$idempotencyKey"
                if (prefs.contains(pending)) return false to "SMS unconfirmed"
                if (!prefs.edit().putBoolean(pending, true).commit()) return false to "SMS storage unavailable"
                return try {
                    transmitCellularSms(context, cleanPhone, cleanText)
                    prefs.edit().putString(KEY_DEDUP_IDS, nextCsv).remove(pending).commit()
                    recordLocalSentSms(context, cleanPhone, chatName, cleanText, idempotencyKey)
                    true to ""
                } catch (t: Throwable) {
                    false to (t.message ?: t.javaClass.simpleName)
                }
            }
            return try {
                transmitCellularSms(context, cleanPhone, cleanText)
                recordLocalSentSms(context, cleanPhone, chatName, cleanText)
                true to ""
            } catch (t: Throwable) {
                false to (t.message ?: t.javaClass.simpleName)
            }
        }
    }

    private fun transmitCellularSms(context: Context, toPhone: String, text: String) {
        @Suppress("DEPRECATION")
        val smsManager = context.getSystemService(SmsManager::class.java) ?: SmsManager.getDefault()
        val parts = smsManager.divideMessage(text)
        if (parts != null && parts.size > 1) {
            smsManager.sendMultipartTextMessage(toPhone, null, parts, null, null)
        } else {
            smsManager.sendTextMessage(toPhone, null, text, null, null)
        }
    }

    private fun recordLocalSentSms(context: Context, toPhone: String, chatName: String, text: String, clientId: String = "") {
        val digits = normalizePhoneDigits(toPhone)
        val resolved = RelayAvatars.resolveNameByPhone(context, toPhone).orEmpty()
        val displayTitle = sanitizeDisplayName(chatName).ifBlank { resolved.ifBlank { toPhone } }
        val tsMs = System.currentTimeMillis()
        RelayStore.insertSyncedMessage(
            context = context,
            channel = RelayChannel.SMS,
            chatJid = digits.ifBlank { toPhone },
            chatPhone = digits,
            chatName = displayTitle,
            sender = "Thomas",
            body = text,
            timestampMs = tsMs,
            clientId = clientId,
            refresh = true,
        )
    }

    private fun acceptLoop(serverSocket: ServerSocket) {
        while (!serverSocket.isClosed) {
            val client = try {
                serverSocket.accept()
            } catch (_: Throwable) {
                break
            }
            pool.execute { handleClient(client) }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 10_000
            val ctx = appContext ?: return
            val config = RelayGateway.loadConfig(ctx)
            if (config == null || config.token.isBlank()) {
                writeJsonResponse(sock, 503, JSONObject().put("ok", false).put("error", "Gateway token unconfigured"))
                return
            }
            val input = BufferedInputStream(sock.getInputStream())
            val reqLine = readAsciiLine(input) ?: return
            val parts = reqLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val fullTarget = parts[1]
            val path = fullTarget.substringBefore('?')
            val query = fullTarget.substringAfter('?', "")

            var authHeader: String? = null
            var contentLength = 0
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val k = line.substring(0, colon).trim().lowercase()
                    val v = line.substring(colon + 1).trim()
                    if (k == "authorization") authHeader = v
                    if (k == "content-length") contentLength = v.toIntOrNull()?.coerceIn(0, MAX_BODY_BYTES) ?: 0
                }
            }

            if (!constantTimeBearerMatches(authHeader, config.token)) {
                writeJsonResponse(sock, 401, JSONObject().put("ok", false).put("error", "Unauthorized"))
                return
            }

            val bodyText = if (contentLength > 0) {
                val buf = ByteArray(contentLength)
                var off = 0
                while (off < contentLength) {
                    val n = input.read(buf, off, contentLength - off)
                    if (n <= 0) break
                    off += n
                }
                String(buf, 0, off, Charsets.UTF_8)
            } else {
                ""
            }

            when {
                method == "GET" && path == "/relay/peer/status" -> {
                    val hasReadSms = ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
                    val hasSendSms = ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
                    val resp = JSONObject()
                        .put("ok", true)
                        .put("device", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                        .put("sms_ready", hasSendSms)
                        .put("read_sms", hasReadSms)
                        .put("send_sms", hasSendSms)
                        .put("mesh_url", currentMeshUrl())
                    writeJsonResponse(sock, 200, resp)
                }

                method == "GET" && path == "/relay/peer/messages" -> {
                    val params = parseQueryParams(query)
                    val sinceMs = params["since_ms"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                    val channelFilter = params["channel"]?.trim()?.uppercase().orEmpty()
                    val limit = params["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 300
                    runCatching { RelaySmsSync.syncBlocking(ctx, pushGateway = false) }
                    val exported = RelayStore.exportMessagesForSync(
                        context = ctx,
                        sinceMs = sinceMs,
                        channelFilter = channelFilter,
                        limit = limit,
                    )
                    val arr = JSONArray()
                    for (item in exported) arr.put(item)
                    writeJsonResponse(
                        sock,
                        200,
                        JSONObject().put("ok", true).put("messages", arr),
                    )
                }

                method == "GET" && path == "/relay/peer/favorites" -> {
                    val arr = JSONArray()
                    for (d in RelayStore.listPinnedFavoriteDescriptors()) {
                        arr.put(
                            JSONObject()
                                .put("fav_key", d.favKey)
                                .put("channel", d.channel)
                                .put("display_name", d.displayName)
                                .put("phone_digits", d.phoneDigits)
                                .put("pinned", true),
                        )
                    }
                    writeJsonResponse(
                        sock,
                        200,
                        JSONObject().put("ok", true).put("favorites", arr),
                    )
                }

                method == "POST" && path == "/relay/peer/visibility" -> {
                    val changes = JSONObject(bodyText)
                    writeJsonResponse(sock, 200, JSONObject().put("ok", true)
                        .put("visibility", RelayStore.exchangeVisibility(ctx, changes)))
                }

                method == "POST" && path == "/relay/peer/favorites" -> {
                    val reqJson = runCatching { JSONObject(bodyText) }.getOrNull()
                    if (reqJson == null) {
                        writeJsonResponse(sock, 400, JSONObject().put("ok", false).put("error", "Invalid JSON"))
                        return
                    }
                    val updated = RelayStore.applyRemoteFavorite(
                        context = ctx,
                        favKey = reqJson.optNonNullString("fav_key"),
                        displayName = reqJson.optNonNullString("display_name"),
                        phoneDigits = reqJson.optNonNullString("phone_digits"),
                        pinned = reqJson.optBoolean("pinned", false),
                    )
                    writeJsonResponse(sock, 200, JSONObject().put("ok", true).put("updated", updated))
                }

                method == "POST" && path == "/relay/peer/sms/send" -> {
                    val reqJson = runCatching { JSONObject(bodyText) }.getOrNull()
                    if (reqJson == null) {
                        writeJsonResponse(sock, 400, JSONObject().put("ok", false).put("error", "Invalid JSON"))
                        return
                    }
                    val phone = reqJson.optNonNullString("phone").ifBlank { reqJson.optNonNullString("phone_or_handle") }
                    val chatName = reqJson.optNonNullString("chat_name").ifBlank { reqJson.optNonNullString("raw_title") }
                    val text = reqJson.optNonNullString("text")
                    val clientMsgId = reqJson.optNonNullString("client_msg_id")
                    val (ok, err) = sendCellularSmsIdempotent(
                        context = ctx,
                        toPhone = phone,
                        chatName = chatName,
                        text = text,
                        idempotencyKey = clientMsgId,
                    )
                    if (!ok) {
                        writeJsonResponse(sock, 502, JSONObject().put("ok", false).put("error", err))
                    } else {
                        RelaySmsSync.syncAsync(ctx)
                        val nowUnix = System.currentTimeMillis() / 1000L
                        writeJsonResponse(
                            sock,
                            200,
                            JSONObject()
                                .put("ok", true)
                                .put("channel", "SMS")
                                .put("msg_id", clientMsgId.ifBlank { "peer:$nowUnix" })
                                .put("ts", nowUnix)
                                .put("queued", false)
                                .put("delivery_status", "sent"),
                        )
                    }
                }

                else -> {
                    writeJsonResponse(sock, 404, JSONObject().put("ok", false).put("error", "Not found"))
                }
            }
        }
    }

    private fun readAsciiLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 8192) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') sb.setLength(sb.length - 1)
                return sb.toString()
            }
            sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val out = HashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isBlank()) continue
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                val v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                out[k] = v
            }
        }
        return out
    }

    private fun writeJsonResponse(socket: Socket, statusCode: Int, payload: JSONObject) {
        val statusText = when (statusCode) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            502 -> "Bad Gateway"
            503 -> "Service Unavailable"
            else -> "Error"
        }
        val bodyBytes = payload.toString().toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $statusCode $statusText\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bodyBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        val out = socket.getOutputStream()
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(bodyBytes)
        out.flush()
    }
}
