package de.mm20.launcher2.ui.starship.paloma

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lightweight authenticated MCP server (Streamable HTTP, JSON responses) exposing Paloma's phone_* tools
 * to an external agent such as Claude Code / SideSystem.
 *
 * - Loopback listener (127.0.0.1:[PORT]) runs whenever Monolith's shell service is up. It is inert
 *   until a lease exists.
 * - Mesh listener binds to the WireGuard interface address ([MESH_IFACE], else any `wg*`) ONLY while
 *   at least one `remote` lease is live, and closes when the last one ends.
 * - Every /mcp request needs `Authorization: Bearer <lease token>`; leases are time-bounded and are
 *   approved on-device (biometric / device credential) or with the SideSystem local secret.
 */
object PalomaAgentMcpServer {
    const val PORT = 8765
    const val MESH_IFACE = "lean-mesh"
    const val ACTION_STOP = "de.mm20.launcher2.paloma.AGENT_STOP"
    private const val TAG = "PalomaAgentMcp"
    private const val CHANNEL_ID = "paloma_agent_control"
    private const val APPROVAL_CHANNEL_ID = "paloma_agent_approval"
    private const val NOTIF_ID = 7731
    private const val MAX_BODY = 64 * 1024
    private const val INDICATOR_IDLE_MS = 8_000L
    const val TOKEN_FILE = "paloma-agent-lease.token"
    const val SECRET_FILE = "paloma-agent-local-secret"

    private val toolLock = ReentrantLock()
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "paloma-mcp").apply { isDaemon = true } }

    @Volatile private var appContext: Context? = null
    @Volatile private var loopbackSocket: ServerSocket? = null
    @Volatile private var meshSocket: ServerSocket? = null
    @Volatile private var started = false
    @Volatile private var lastCallMs = 0L
    @Volatile private var indicatorOn = false
    @Volatile private var indicatorLabel = ""

    private lateinit var protocol: PalomaAgentMcpProtocol

    fun ensureStarted(context: Context) {
        if (started) return
        synchronized(this) {
            if (started) return
            val ctx = context.applicationContext
            appContext = ctx
            protocol = PalomaAgentMcpProtocol(
                PalomaAgentMcpProtocol.toMcpTools(PalomaMcpClients.buildToolSchemas()),
                ::runTool,
            )
            ensureLocalSecret(ctx)
            PalomaAgentLeases.onChanged = { pool.execute { syncState() } }
            try {
                val ss = ServerSocket(PORT, 8, InetAddress.getByName("127.0.0.1"))
                loopbackSocket = ss
                pool.execute { acceptLoop(ss, remoteListener = false) }
            } catch (t: Throwable) {
                Log.e(TAG, "loopback bind failed", t)
                return
            }
            pool.execute {
                while (true) {
                    try {
                        Thread.sleep(2000)
                        PalomaAgentLeases.purgeExpired()
                        syncState()
                    } catch (_: InterruptedException) {
                        return@execute
                    } catch (t: Throwable) {
                        Log.w(TAG, "watchdog", t)
                    }
                }
            }
            started = true
        }
    }

    // ---- lease / indicator / listener state -------------------------------------------------

    private fun syncState() {
        val ctx = appContext ?: return
        val leases = PalomaAgentLeases.active()

        // Mesh listener only while a remote lease is live.
        if (leases.any { it.remote }) openMeshIfNeeded() else closeMesh()

        if (leases.isEmpty()) {
            File(ctx.filesDir, TOKEN_FILE).delete()
            if (indicatorOn) setIndicator(false, "")
            cancelNotification(ctx)
            return
        }
        postNotification(ctx, leases.maxOf { it.expiresAtMs })
        if (indicatorOn && System.currentTimeMillis() - lastCallMs > INDICATOR_IDLE_MS) {
            setIndicator(false, "")
        }
    }

    private fun setIndicator(on: Boolean, label: String) {
        indicatorOn = on
        indicatorLabel = label
        PalomaHarness.setExternalAgent(on, label)
    }

    /** Called by the approval activity / local-secret flow after on-device approval. */
    fun grantLease(context: Context, ttlSec: Long, remote: Boolean, label: String, via: String): Pair<PalomaAgentLease, String> {
        ensureStarted(context)
        val (lease, token) = PalomaAgentLeases.mint(ttlSec, remote, label, via)
        // Hand the token to SideSystem (root) via an owner-only file; it is deleted when leases end.
        val f = File(context.filesDir, TOKEN_FILE)
        f.writeText(token)
        f.setReadable(false, false); f.setReadable(true, true)
        f.setWritable(false, false); f.setWritable(true, true)
        return lease to token
    }

    /** Instant kill switch: revoke every lease, drop the mesh listener, clear the indicator. */
    fun killSwitch() {
        PalomaAgentLeases.revokeAll()
        pending.clear()
        closeMesh()
        if (indicatorOn) setIndicator(false, "")
        appContext?.let {
            File(it.filesDir, TOKEN_FILE).delete()
            cancelNotification(it)
        }
    }

    // ---- on-device (biometric) approval flow ------------------------------------------------

    class PendingLease(val id: String, val ttlSec: Long, val remote: Boolean, val label: String, val createdMs: Long) {
        @Volatile var status = "pending" // pending | approved | denied
        @Volatile var token: String? = null
    }

    private val pending = java.util.concurrent.ConcurrentHashMap<String, PendingLease>()
    private val denials = java.util.concurrent.ConcurrentLinkedDeque<Long>()
    private const val REQUEST_TTL_MS = 60_000L

    fun pendingRequest(id: String): PendingLease? = pending[id]?.takeIf { System.currentTimeMillis() - it.createdMs < REQUEST_TTL_MS }

    private fun requestLease(ctx: Context, ttlSec: Long, remote: Boolean, label: String): PendingLease? {
        val now = System.currentTimeMillis()
        pending.values.removeAll { now - it.createdMs >= REQUEST_TTL_MS }
        while (denials.peekFirst()?.let { now - it > 300_000L } == true) denials.pollFirst()
        if (denials.size >= 3 || pending.isNotEmpty()) return null // cooldown / one prompt at a time
        val idBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val p = PendingLease(
            Base64.getUrlEncoder().withoutPadding().encodeToString(idBytes),
            PalomaAgentLeases.clampTtl(ttlSec), remote, label.take(40).ifBlank { "external agent" }, now,
        )
        pending[p.id] = p
        val i = Intent(ctx, PalomaAgentApprovalActivity::class.java)
            .putExtra(PalomaAgentApprovalActivity.EXTRA_ID, p.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(APPROVAL_CHANNEL_ID, "Agent approval requests", NotificationManager.IMPORTANCE_HIGH))
        runCatching {
            nm.notify(NOTIF_ID + 1, Notification.Builder(ctx, APPROVAL_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
                .setContentTitle("Approve agent phone control?")
                .setContentText("${p.label} wants to drive this phone")
                .setContentIntent(PendingIntent.getActivity(ctx, 1, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true).setTimeoutAfter(REQUEST_TTL_MS).build())
        }
        runCatching { ctx.startActivity(i) } // allowed via SYSTEM_ALERT_WINDOW; notification is the fallback
        return p
    }

    fun resolveRequest(ctx: Context, id: String, approved: Boolean) {
        val p = pendingRequest(id) ?: return
        if (p.status != "pending") return
        if (approved) {
            val (_, token) = grantLease(ctx, p.ttlSec, p.remote, p.label, "biometric")
            p.token = token
            p.status = "approved"
        } else {
            p.status = "denied"
            denials.addLast(System.currentTimeMillis())
        }
        runCatching { (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID + 1) }
    }

    private fun ensureLocalSecret(ctx: Context) {
        val f = File(ctx.filesDir, SECRET_FILE)
        if (f.exists() && f.length() > 0) return
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        f.writeText(Base64.getUrlEncoder().withoutPadding().encodeToString(raw))
        f.setReadable(false, false); f.setReadable(true, true)
        f.setWritable(false, false); f.setWritable(true, true)
    }

    private fun localSecretMatches(candidate: String?): Boolean {
        val ctx = appContext ?: return false
        if (candidate.isNullOrBlank()) return false
        val secret = runCatching { File(ctx.filesDir, SECRET_FILE).readText().trim() }.getOrNull() ?: return false
        return MessageDigest.isEqual(secret.toByteArray(), candidate.trim().toByteArray())
    }

    // ---- notification (persistent indicator + kill switch) ----------------------------------

    private fun postNotification(ctx: Context, expiresAtMs: Long) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Agent phone control", NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getBroadcast(
            ctx, 0,
            Intent(ACTION_STOP).setPackage(ctx.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("Agent can control this phone")
            .setContentText("Lease ends in ${((expiresAtMs - System.currentTimeMillis()) / 60000L).coerceAtLeast(0)} min")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        runCatching { nm.notify(NOTIF_ID, n) }
    }

    private fun cancelNotification(ctx: Context) {
        runCatching { (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID) }
    }

    // ---- listeners --------------------------------------------------------------------------

    /** Address of the WireGuard interface, or null when it is down. */
    private fun meshAddress(): InetAddress? {
        val ifaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull() ?: return null
        val chosen = ifaces.firstOrNull { it.name == MESH_IFACE && it.isUp }
            ?: ifaces.firstOrNull { it.name.startsWith("wg") && it.isUp }
        return chosen?.inetAddresses?.toList()?.firstOrNull { it is Inet4Address }
    }

    @Synchronized private fun openMeshIfNeeded() {
        if (meshSocket?.isClosed == false) return
        val addr = meshAddress() ?: return
        try {
            val ss = ServerSocket(PORT, 8, addr)
            meshSocket = ss
            pool.execute { acceptLoop(ss, remoteListener = true) }
            Log.i(TAG, "mesh listener on ${addr.hostAddress}:$PORT")
        } catch (t: Throwable) {
            Log.w(TAG, "mesh bind failed", t)
        }
    }

    @Synchronized private fun closeMesh() {
        meshSocket?.let { runCatching { it.close() } }
        meshSocket = null
    }

    private fun acceptLoop(ss: ServerSocket, remoteListener: Boolean) {
        while (!ss.isClosed) {
            val s = try { ss.accept() } catch (_: Throwable) { return }
            pool.execute { serve(s, remoteListener) }
        }
    }

    // ---- HTTP -------------------------------------------------------------------------------

    private class Req(val method: String, val path: String, val headers: Map<String, String>, val body: String)

    private fun serve(s: Socket, remoteListener: Boolean) {
        s.use {
            try {
                s.soTimeout = 10_000
                val req = readRequest(BufferedInputStream(s.getInputStream())) ?: return
                val peerLoopback = s.inetAddress?.isLoopbackAddress == true
                // Loopback listener only serves loopback peers; mesh listener only serves non-loopback.
                if (peerLoopback == remoteListener) return respond(s, 403, "forbidden")
                // DNS-rebinding / browser defence: no legitimate agent client sends an Origin header.
                if (req.headers.containsKey("origin")) return respond(s, 403, "origin not allowed")
                route(s, req, peerLoopback)
            } catch (t: Throwable) {
                runCatching { respond(s, 400, "bad request") }
            }
        }
    }

    private fun route(s: Socket, req: Req, peerLoopback: Boolean) {
        val path = req.path.substringBefore('?')
        when {
            path == "/lease" && req.method == "POST" -> {
                if (!peerLoopback) return respond(s, 403, "local only")
                if (!localSecretMatches(req.headers["x-paloma-local-secret"])) return respond(s, 401, "bad secret")
                val b = runCatching { JSONObject(req.body.ifBlank { "{}" }) }.getOrDefault(JSONObject())
                val (lease, token) = grantLease(
                    appContext ?: return respond(s, 503, "not ready"),
                    b.optLong("ttl_sec", PalomaAgentLeases.DEFAULT_TTL_SEC),
                    b.optBoolean("remote", false),
                    b.optString("label", "sidesystem"),
                    "local-secret",
                )
                respondJson(s, 200, JSONObject()
                    .put("token", token).put("lease_id", lease.id)
                    .put("expires_in_sec", (lease.expiresAtMs - System.currentTimeMillis()) / 1000)
                    .put("remote", lease.remote))
            }
            // Biometric flow: loopback agent asks, user approves on-device, agent polls once for the token.
            path == "/lease/request" && req.method == "POST" -> {
                if (!peerLoopback) return respond(s, 403, "local only")
                val b = runCatching { JSONObject(req.body.ifBlank { "{}" }) }.getOrDefault(JSONObject())
                val remote = b.optBoolean("remote", false)
                if (remote && meshAddress() == null) return respond(s, 409, "mesh interface $MESH_IFACE is down")
                val p = requestLease(
                    appContext ?: return respond(s, 503, "not ready"),
                    b.optLong("ttl_sec", PalomaAgentLeases.DEFAULT_TTL_SEC), remote, b.optString("label", "agent"),
                ) ?: return respond(s, 429, "another request pending or too many denials")
                respondJson(s, 200, JSONObject().put("request_id", p.id).put("expires_in_sec", REQUEST_TTL_MS / 1000))
            }
            path == "/lease/request" && req.method == "GET" -> {
                if (!peerLoopback) return respond(s, 403, "local only")
                val id = req.path.substringAfter("id=", "").substringBefore('&')
                val p = pendingRequest(id) ?: return respond(s, 404, "unknown or expired")
                val out = JSONObject().put("status", p.status)
                if (p.status == "approved") {
                    out.put("token", p.token).put("remote", p.remote)
                    p.token = null; pending.remove(id) // single pickup
                } else if (p.status == "denied") pending.remove(id)
                respondJson(s, 200, out)
            }
            path == "/mcp" -> {
                val lease = bearerLease(req.headers["authorization"])
                    ?: return respond(s, 401, "lease required", extra = "WWW-Authenticate: Bearer realm=\"paloma\"\r\n")
                if (!peerLoopback && !lease.remote) return respond(s, 403, "lease is not remote-enabled")
                when (req.method) {
                    "POST" -> {
                        val parsed = runCatching {
                            val t = req.body.trim()
                            if (t.startsWith("[")) JSONArray(t) else JSONObject(t)
                        }.getOrNull() ?: return respondJson(s, 200,
                            JSONObject().put("jsonrpc", "2.0").put("id", JSONObject.NULL)
                                .put("error", JSONObject().put("code", -32700).put("message", "Parse error")))
                        if (parsed is JSONArray) {
                            val out = JSONArray()
                            for (i in 0 until parsed.length()) parsed.optJSONObject(i)?.let { protocol.handle(it)?.let(out::put) }
                            if (out.length() == 0) respond(s, 202, "") else respondJson(s, 200, out)
                        } else {
                            val resp = protocol.handle(parsed as JSONObject)
                            if (resp == null) respond(s, 202, "") else respondJson(s, 200, resp)
                        }
                    }
                    "DELETE" -> respond(s, 200, "")
                    else -> respond(s, 405, "SSE stream not offered", extra = "Allow: POST, DELETE\r\n")
                }
            }
            else -> respond(s, 404, "not found")
        }
    }

    private fun bearerLease(header: String?): PalomaAgentLease? {
        val h = header ?: return null
        if (!h.startsWith("Bearer ", ignoreCase = true)) return null
        return PalomaAgentLeases.validate(h.substring(7).trim())
    }

    private fun readRequest(input: InputStream): Req? {
        fun line(): String? {
            val sb = StringBuilder()
            while (true) {
                val c = input.read()
                if (c < 0) return if (sb.isEmpty()) null else sb.toString()
                if (c == '\n'.code) return sb.toString().trimEnd('\r')
                sb.append(c.toChar())
                if (sb.length > 8192) return null
            }
        }
        val first = line() ?: return null
        val parts = first.split(" ")
        if (parts.size < 2) return null
        val headers = HashMap<String, String>()
        var count = 0
        while (true) {
            val l = line() ?: return null
            if (l.isEmpty()) break
            if (++count > 64) return null
            val i = l.indexOf(':')
            if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
        }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        if (len < 0 || len > MAX_BODY) return null
        val buf = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = input.read(buf, off, len - off)
            if (n < 0) return null
            off += n
        }
        return Req(parts[0].uppercase(), parts[1], headers, String(buf, Charsets.UTF_8))
    }

    private fun respondJson(s: Socket, code: Int, body: Any) =
        respond(s, code, body.toString(), contentType = "application/json")

    private fun respond(s: Socket, code: Int, body: String, contentType: String = "text/plain", extra: String = "") {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (code) { 200 -> "OK"; 202 -> "Accepted"; 400 -> "Bad Request"; 401 -> "Unauthorized"
            403 -> "Forbidden"; 404 -> "Not Found"; 405 -> "Method Not Allowed"; 409 -> "Conflict"
            429 -> "Too Many Requests"; else -> "Error" }
        val head = "HTTP/1.1 $code $reason\r\nContent-Type: $contentType; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n$extra\r\n"
        s.getOutputStream().apply { write(head.toByteArray()); write(bytes); flush() }
    }

    // ---- tool execution ---------------------------------------------------------------------

    private fun runTool(name: String, args: JSONObject): PalomaMcpToolResult {
        val ctx = appContext ?: return PalomaMcpToolResult("Monolith not ready.", isError = true)
        if (!toolLock.tryLock(30, TimeUnit.SECONDS)) {
            return PalomaMcpToolResult("Phone is busy with another agent call.", isError = true)
        }
        try {
            // Re-check after waiting: the kill switch may have fired while we queued.
            if (PalomaAgentLeases.active().isEmpty()) {
                return PalomaMcpToolResult("Lease revoked or expired. The user stopped agent control.", isError = true)
            }
            if (PalomaHarness.isRunActive()) {
                return PalomaMcpToolResult("Paloma is busy with her own task right now; retry shortly.", isError = true)
            }
            lastCallMs = System.currentTimeMillis()
            val label = PalomaAgentLeases.active().firstOrNull()?.label.orEmpty()
            val step = args.optString("comment").trim().ifEmpty { PalomaMcpClients.describeToolStep(name, args) }
            setIndicator(true, "$label · ${step.take(40)}")
            val out = PalomaMcpClients.executeTool(ctx, PalomaSecrets(), name, args)
            lastCallMs = System.currentTimeMillis()
            val img = out.imageDataUrl
            return if (img != null && img.startsWith("data:") && img.contains(",")) {
                PalomaMcpToolResult(
                    out.output,
                    imageBase64 = img.substringAfter(','),
                    imageMime = img.substringAfter("data:").substringBefore(';').ifBlank { "image/jpeg" },
                )
            } else PalomaMcpToolResult(out.output)
        } catch (t: Throwable) {
            return PalomaMcpToolResult("Tool failed: ${t.message?.take(120)}", isError = true)
        } finally {
            toolLock.unlock()
        }
    }
}
