package de.mm20.launcher2.ui.starship.relay

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Syncs recent local incoming and outgoing SMS messages from Android's [Telephony.Sms]
 * content provider into [RelayStore] when `READ_SMS` permission is granted.
 */
object RelaySmsSync {
    private const val TAG = "RelaySmsSync"
    private const val PREFS_NAME = "relay_sms_sync"
    private const val KEY_SINCE_MS = "RelaySmsSync.sinceMs"
    private const val INITIAL_WINDOW_MS = 14L * 24L * 60L * 60L * 1000L
    private const val OVERLAP_MS = 5_000L
    private const val MAX_ROWS = 200

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = AtomicBoolean(false)

    fun syncAsync(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            runCatching { syncInternal(appContext) }
                .onFailure { Log.d(TAG, "sms sync error: ${it.javaClass.simpleName}") }
        }
    }

    fun syncNowAsync(context: Context) = syncAsync(context)

    private fun syncInternal(context: Context) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        if (!inFlight.compareAndSet(false, true)) return

        try {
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
        } finally {
            inFlight.set(false)
        }
    }
}
