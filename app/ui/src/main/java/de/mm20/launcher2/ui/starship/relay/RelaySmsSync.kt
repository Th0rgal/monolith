package de.mm20.launcher2.ui.starship.relay

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Syncs local incoming and outgoing SMS messages from Android's [Telephony.Sms] content provider
 * into [RelayStore], mirrors mobile SMS activity (including SMS sent directly from the phone) to
 * the Relay gateway (`POST /api/relay/messages/ingest`), and drains queued Desktop -> Mobile SMS
 * outbox items via Android's `SmsManager` whenever the phone is connected or reconnects.
 */
object RelaySmsSync {
    private const val TAG = "RelaySmsSync"
    private const val PREFS_NAME = "relay_sms_sync"
    private const val KEY_SINCE_MS = "RelaySmsSync.sinceMs"
    private const val KEY_GATEWAY_PUSH_SINCE_MS = "RelaySmsSync.gatewayPushSinceMs"
    private const val INITIAL_WINDOW_MS = 14L * 24L * 60L * 60L * 1000L
    private const val OVERLAP_MS = 5_000L
    private const val GATEWAY_OVERLAP_MS = 30_000L
    private const val MAX_ROWS = 200
    private const val BRIDGE_HEARTBEAT_INTERVAL_MS = 12_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = AtomicBoolean(false)
    private val observerStarted = AtomicBoolean(false)
    private val observer by lazy {
        object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                scope.launch {
                    // Local receipt must not wait on a stalled gateway upload.
                    runCatching { syncLocalTelephonySms(app) }
                        .onFailure { RelayHealth.report("inbox", "Cannot read SMS inbox") }
                    syncAsync(app)
                }
            }
        }
    }
    private lateinit var app: Context
    private val loopStarted = AtomicBoolean(false)

    fun startPeriodicBridgeLoop(context: Context) {
        val appContext = context.applicationContext
        if (!loopStarted.compareAndSet(false, true)) return
        app = appContext
        scope.launch {
            var nextTextSync = 0L
            while (true) {
                // Source apps can collapse or omit notifications while the inbox is closed.
                val now = android.os.SystemClock.elapsedRealtime()
                val problems = RelayHealth.issues.value
                if (now >= nextTextSync || "gateway" in problems || "texts" in problems ||
                    RelayBridgeClient.bridges.value.any { it.needsAttention }) {
                    RelayBridgeClient.refreshStatusAsync(appContext)
                    RelayTextSync.syncFastAsync(appContext)
                    nextTextSync = now + 60_000L
                }
                runCatching { syncBlocking(appContext, pushGateway = true) }
                    .onFailure { Log.d(TAG, "periodic sms bridge error: ${it.javaClass.simpleName}") }
                runCatching { RelayHealth.check(appContext) }
                delay(BRIDGE_HEARTBEAT_INTERVAL_MS)
            }
        }
    }

    /** Triggered immediately when Android reports network connectivity restored (`onAvailable`). */
    fun onNetworkAvailable(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            runCatching {
                RelayMobilePeerServer.refreshMeshListener()
                // Link callbacks can precede usable DNS during Wi-Fi/cellular handover.
                delay(2_000L)
                RelayBridgeClient.refreshStatusAsync(appContext)
                RelayTextSync.syncFastAsync(appContext)
                syncBlocking(appContext, pushGateway = true)
                RelayHealth.check(appContext)
            }.onFailure { Log.d(TAG, "onNetworkAvailable sync error: ${it.javaClass.simpleName}") }
        }
    }

    fun syncAsync(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            runCatching { syncBlocking(appContext, pushGateway = true) }
                .onFailure { Log.d(TAG, "sms sync error: ${it.javaClass.simpleName}") }
        }
    }

    fun syncNowAsync(context: Context) = syncAsync(context)

    fun syncBlocking(context: Context, pushGateway: Boolean = true) {
        if (!inFlight.compareAndSet(false, true)) return
        try {
            runCatching { syncLocalTelephonySms(context) }
                .onFailure { RelayHealth.report("inbox", "Cannot read SMS inbox") }
            if (pushGateway) {
                val ok = runCatching { pushGatewaySmsAndDrainOutbox(context) }.getOrDefault(false)
                RelayHealth.report("upload", if (ok) null else "SMS upload failed · retrying")
            }
        } finally {
            inFlight.set(false)
        }
    }

    /** Backfill on first use of the SMS filter. Keep the gateway's push cursor independent. */
    fun loadHistory(context: Context) {
        syncLocalTelephonySms(context, includeHistory = true)
    }

    @Synchronized
    private fun syncLocalTelephonySms(context: Context, includeHistory: Boolean = false) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            RelayHealth.report("inbox", "Allow SMS access in Android settings")
            return
        }
        if (::app.isInitialized && !observerStarted.get()) {
            runCatching { context.contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer) }
                .onSuccess { observerStarted.set(true) }
        }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val nowMs = System.currentTimeMillis()
        val storedSince = prefs.getLong(KEY_SINCE_MS, 0L)
        val backfill = includeHistory && !prefs.getBoolean("historyImported", false)
        val effectiveSince = if (backfill) {
            0L
        } else if (storedSince > 0L) {
            (storedSince - OVERLAP_MS).coerceAtLeast(0L)
        } else {
            (nowMs - INITIAL_WINDOW_MS).coerceAtLeast(0L)
        }

        val projection = arrayOf(
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.TYPE,
            Telephony.Sms.READ,
            Telephony.Sms._ID,
        )
        val selection = "${Telephony.Sms.DATE} > ? AND ${Telephony.Sms.TYPE} IN (?, ?)"
        val selectionArgs = arrayOf(
            effectiveSince.toString(),
            Telephony.Sms.MESSAGE_TYPE_INBOX.toString(),
            Telephony.Sms.MESSAGE_TYPE_SENT.toString(),
        )

        val names = mutableMapOf<String, String>()
        var insertedAny = false
        var maxDateMs = storedSince
        try {
            val cursor = context.contentResolver.query(
                Telephony.Sms.CONTENT_URI, projection, selection, selectionArgs,
                "${Telephony.Sms.DATE} DESC",
            ) ?: error("SMS provider unavailable")
            cursor.use {
                while (it.moveToNext()) {
                    val address = it.getString(0)?.trim().orEmpty()
                    val body = it.getString(1)?.trim().orEmpty()
                    val dateMs = it.getLong(2)
                    if (address.isEmpty() || body.isEmpty() || dateMs <= 0L) continue
                    val name = names.getOrPut(address) {
                        RelayAvatars.resolveNameByPhone(context, address).orEmpty().ifBlank { address }
                    }
                    val inserted = RelayStore.ingestSyncedSms(
                        context = context, phone = address, displayName = name,
                        body = body, timestampMs = dateMs, alreadyRead = it.getInt(4) == 1,
                        providerId = it.getLong(5), syncedThrough = storedSince,
                        outgoing = it.getInt(3) == Telephony.Sms.MESSAGE_TYPE_SENT,
                    )
                    if (inserted != null) {
                        insertedAny = true
                        if (shouldAlertSms(nowMs - dateMs, it.getInt(4) == 1,
                                it.getInt(3) == Telephony.Sms.MESSAGE_TYPE_SENT, includeHistory)) {
                            RelayNotificationPoster.notifyIncomingMessage(context, inserted, RelayChannel.SMS,
                                name, name, body, dateMs)
                        }
                    }
                    maxDateMs = maxOf(maxDateMs, dateMs)
                }
            }
            RelayHealth.report("inbox", null)
            if (maxDateMs > storedSince || backfill) {
                prefs.edit().apply {
                    putLong(KEY_SINCE_MS, maxDateMs)
                    if (backfill) putBoolean("historyImported", true)
                }.apply()
            }
        } finally {
            if (insertedAny) RelayStore.notifyMessagesChanged()
        }
    }

    /**
     * Pushes any unsynced incoming & mobile-sent SMS rows from [RelayStore] to the Relay gateway
     * (`POST /api/relay/messages/ingest`) and drains queued Desktop -> Mobile SMS outbox jobs.
     */
    private fun pushGatewaySmsAndDrainOutbox(context: Context): Boolean {
        val config = RelayGateway.loadConfig(context) ?: return false
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val nowMs = System.currentTimeMillis()
        val storedGatewaySince = prefs.getLong(KEY_GATEWAY_PUSH_SINCE_MS, 0L)
        val querySinceMs = if (storedGatewaySince > 0L) {
            (storedGatewaySince - GATEWAY_OVERLAP_MS).coerceAtLeast(0L)
        } else {
            (nowMs - INITIAL_WINDOW_MS).coerceAtLeast(0L)
        }

        val smsItems = RelayStore.exportMessagesForSync(
            context = context,
            sinceMs = querySinceMs,
            channelFilter = "SMS",
            limit = MAX_ROWS,
        )
        val hasSendSms = ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Motorola Razr 60 Ultra" }
        val meshUrl = RelayMobilePeerServer.currentMeshUrl()

        var conn: HttpURLConnection? = null
        val responseRaw: String? = try {
            val endpoint = if (smsItems.isNotEmpty()) {
                "${config.baseUrl}/api/relay/messages/ingest"
            } else {
                "${config.baseUrl}/api/relay/sms/heartbeat"
            }
            conn = (URI(endpoint).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = RELAY_HTTP_CONNECT_TIMEOUT_MS
                readTimeout = RELAY_HTTP_READ_TIMEOUT_MS
                setRequestProperty("Authorization", "Bearer ${config.token}")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                doOutput = true
            }
            val payload = JSONObject()
                .put("device_id", "razr")
                .put("device_name", deviceName)
                .put("mesh_url", meshUrl)
                .put("sms_ready", hasSendSms && "inbox" !in RelayHealth.issues.value)
            if (smsItems.isNotEmpty()) {
                val arr = JSONArray()
                for (it in smsItems) arr.put(it)
                payload.put("messages", arr)
            } else {
                payload.put("claim_outbox", hasSendSms && "inbox" !in RelayHealth.issues.value)
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            val code = conn.responseCode
            if (code in 200..299) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }

        if (responseRaw == null) return false
        val response = JSONObject(responseRaw)
        if (!response.optBoolean("ok") || !response.has("mobile")) return false

        val accepted = response.optInt("rejected", 0) == 0
        if (accepted && smsItems.isNotEmpty()) {
            val maxTsMs = smsItems.maxOfOrNull { it.optLong("ts_ms", 0L) } ?: 0L
            if (maxTsMs > storedGatewaySince) {
                prefs.edit().putLong(KEY_GATEWAY_PUSH_SINCE_MS, maxTsMs).apply()
            }
        }

        response.optJSONObject("mobile")?.let { RelayBridgeClient.onSmsHeartbeat(it, hasSendSms) }
        val outboxArr = response.optJSONArray("outbox") ?: return accepted
        for (i in 0 until outboxArr.length()) {
            val job = outboxArr.optJSONObject(i) ?: continue
            val outboxId = job.optNonNullString("outbox_id")
            val clientMsgId = job.optNonNullString("client_msg_id").ifBlank { outboxId }
            val toPhone = job.optNonNullString("to_phone")
            val chatName = job.optNonNullString("chat_name")
            val text = job.optNonNullString("text")
            if (outboxId.isEmpty() || toPhone.isEmpty() || text.isEmpty()) continue

            val (ok, err) = RelayMobilePeerServer.sendCellularSmsIdempotent(
                context = context,
                toPhone = toPhone,
                chatName = chatName,
                text = text,
                idempotencyKey = clientMsgId,
            )
            ackGatewayOutboxItem(config, outboxId, ok, err)
        }
        return accepted
    }

    private fun ackGatewayOutboxItem(
        config: RelayGatewayConfig,
        outboxId: String,
        ok: Boolean,
        error: String,
    ) {
        var conn: HttpURLConnection? = null
        try {
            val url = "${config.baseUrl}/api/relay/sms/outbox/$outboxId/ack"
            conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = RELAY_HTTP_CONNECT_TIMEOUT_MS
                readTimeout = RELAY_HTTP_READ_TIMEOUT_MS
                setRequestProperty("Authorization", "Bearer ${config.token}")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                doOutput = true
            }
            val payload = JSONObject()
                .put("ok", ok)
                .put("error", if (ok) "" else error)
                .put("sent_ts_unix", System.currentTimeMillis() / 1000L)
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            conn.responseCode
        } catch (_: Throwable) {
        } finally {
            conn?.disconnect()
        }
    }
}
