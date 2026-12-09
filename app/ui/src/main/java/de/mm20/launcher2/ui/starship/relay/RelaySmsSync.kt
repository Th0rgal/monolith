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
    private val loopStarted = AtomicBoolean(false)

    fun startPeriodicBridgeLoop(context: Context) {
        val appContext = context.applicationContext
        if (!loopStarted.compareAndSet(false, true)) return
        scope.launch {
            while (true) {
                runCatching { syncBlocking(appContext, pushGateway = true) }
                    .onFailure { Log.d(TAG, "periodic sms bridge error: ${it.javaClass.simpleName}") }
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
                syncBlocking(appContext, pushGateway = true)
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
            syncLocalTelephonySms(context)
            if (pushGateway) {
                pushGatewaySmsAndDrainOutbox(context)
            }
        } finally {
            inFlight.set(false)
        }
    }

    private fun syncLocalTelephonySms(context: Context) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val nowMs = System.currentTimeMillis()
        val storedSince = prefs.getLong(KEY_SINCE_MS, 0L)
        val effectiveSince = if (storedSince > 0L) {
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
        )
        val selection = "${Telephony.Sms.DATE} > ? AND ${Telephony.Sms.TYPE} IN (?, ?)"
        val selectionArgs = arrayOf(
            effectiveSince.toString(),
            Telephony.Sms.MESSAGE_TYPE_INBOX.toString(),
            Telephony.Sms.MESSAGE_TYPE_SENT.toString(),
        )

        data class SmsRow(
            val address: String,
            val body: String,
            val dateMs: Long,
            val type: Int,
            val read: Boolean,
        )

        val rows = mutableListOf<SmsRow>()
        context.contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            "${Telephony.Sms.DATE} DESC",
        )?.use { cursor ->
            while (cursor.moveToNext() && rows.size < MAX_ROWS) {
                val address = cursor.getString(0)?.trim().orEmpty()
                val body = cursor.getString(1)?.trim().orEmpty()
                val dateMs = cursor.getLong(2)
                val type = cursor.getInt(3)
                val read = cursor.getInt(4) == 1
                if (address.isNotEmpty() && body.isNotEmpty() && dateMs > 0L) {
                    rows.add(SmsRow(address, body, dateMs, type, read))
                }
            }
        }

        if (rows.isEmpty()) return

        var insertedAny = false
        var maxDateMs = storedSince

        for (row in rows.asReversed()) {
            if (row.dateMs > maxDateMs) maxDateMs = row.dateMs
            val digits = normalizePhoneDigits(row.address)
            val resolvedName = RelayAvatars.resolveNameByPhone(context, row.address).orEmpty()
            val chatKey = digits.ifBlank { row.address }

            val inserted = if (row.type == Telephony.Sms.MESSAGE_TYPE_SENT) {
                RelayStore.insertOutgoingMessage(
                    context = context,
                    channel = RelayChannel.SMS,
                    chatJid = chatKey,
                    chatPhone = digits,
                    chatName = resolvedName.ifBlank { row.address },
                    sender = "Thomas",
                    body = row.body,
                    timestampMs = row.dateMs,
                    refresh = false,
                )
            } else {
                RelayStore.ingestSyncedSmsIncoming(
                    context = context,
                    phone = row.address,
                    displayName = resolvedName.ifBlank { row.address },
                    body = row.body,
                    timestampMs = row.dateMs,
                    alreadyRead = row.read,
                    refresh = false,
                )
            }
            if (inserted) insertedAny = true
        }

        if (insertedAny) {
            RelayStore.notifyMessagesChanged()
        }
        if (maxDateMs > storedSince) {
            prefs.edit().putLong(KEY_SINCE_MS, maxDateMs).apply()
        }
    }

    /**
     * Pushes any unsynced incoming & mobile-sent SMS rows from [RelayStore] to the Relay gateway
     * (`POST /api/relay/messages/ingest`) and drains queued Desktop -> Mobile SMS outbox jobs.
     */
    private fun pushGatewaySmsAndDrainOutbox(context: Context) {
        val config = RelayGateway.loadConfig(context) ?: return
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
                .put("sms_ready", hasSendSms)
            if (smsItems.isNotEmpty()) {
                val arr = JSONArray()
                for (it in smsItems) arr.put(it)
                payload.put("messages", arr)
            } else {
                payload.put("claim_outbox", hasSendSms)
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

        if (responseRaw == null) return

        if (smsItems.isNotEmpty()) {
            val maxTsMs = smsItems.maxOfOrNull { it.optLong("ts_ms", 0L) } ?: 0L
            if (maxTsMs > storedGatewaySince) {
                prefs.edit().putLong(KEY_GATEWAY_PUSH_SINCE_MS, maxTsMs).apply()
            }
        }

        val outboxArr = runCatching { JSONObject(responseRaw).optJSONArray("outbox") }.getOrNull() ?: return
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
