package de.mm20.launcher2.ui.starship.relay

import android.content.ContentValues
import kotlinx.coroutines.flow.update
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.UserManager
import de.mm20.launcher2.ui.starship.paloma.PalomaConfig
import de.mm20.launcher2.ui.starship.paloma.PalomaMcpClients
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

enum class RelayChannel(
    val code: String,
    val label: String,
    val packageName: String,
    val accentHex: Long,
) {
    WHATSAPP("WA", "WhatsApp", "com.whatsapp", 0xFF4ADE80),
    SIGNAL("SG", "Signal", "org.thoughtcrime.securesms", 0xFF60A5FA),
    TELEGRAM("TG", "Telegram", "org.telegram.messenger", 0xFF38BDF8),
    SMS("SMS", "SMS", "com.google.android.apps.messaging", 0xFFFBBF24);

    companion object {
        fun fromPackage(pkg: String): RelayChannel? = entries.firstOrNull { it.packageName == pkg }
        fun fromCode(code: String): RelayChannel = entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: SMS
    }
}

data class RelayIdentity(
    val id: Long,
    val contactId: Long,
    val channel: RelayChannel,
    val conversationKey: String,
    val rawTitle: String,
    val phoneOrHandle: String = "",
    val externalKey: String = "",
)

data class RelayMessage(
    val id: Long,
    val contactId: Long,
    val channel: RelayChannel,
    val conversationKey: String,
    val sender: String,
    val body: String,
    val timestamp: Long,
    val isOutgoing: Boolean,
    val isReadLocally: Boolean,
    val isReadReceiptSent: Boolean,
    val kind: RelayAttachments.Kind = RelayAttachments.Kind.TEXT,
    val ephemeral: RelayAttachments.Ephemeral = RelayAttachments.Ephemeral.NONE,
    val state: RelayAttachments.State = RelayAttachments.State.FINAL,
    val mediaSha256: String? = null,
    val mediaPath: String? = null,
    val mediaMsgId: String? = null,
    val replyToSender: String? = null,
    val replyToText: String? = null,
    val editHistory: List<RelayEditVersion> = emptyList(),
    val editedAt: Long? = null,
    val gatewayId: String? = null,
    val notificationTimestamp: Long? = null,
    val clientId: String? = null,
)

data class RelayContact(
    val id: Long,
    val displayName: String,
    val identities: List<RelayIdentity>,
    val lastMessage: RelayMessage?,
    val unreadLocalCount: Int,
    val hasUnacknowledgedRemote: Boolean,
    val avatarPath: String? = null,
    val isPinned: Boolean = false,
    val isArchived: Boolean = false,
    val isHidden: Boolean = false,
)

data class RelayReactionEntry(
    val targetMessageId: Long,
    val sender: String,
    val emoji: String,
    val isOutgoing: Boolean,
    val timestamp: Long,
)

data class RelaySearchHit(
    val contactId: Long,
    val contactName: String,
    val message: RelayMessage,
)

/**
 * Local SQLite store for the Relay inbox (WhatsApp, Signal, Telegram, SMS).
 * Supports multi-identity contacts, separate local and remote read state,
 * cached notification avatars, and background sync of WhatsApp and SMS messages to Hindsight.
 */
object RelayStore {
    private const val DB_VERSION = 12
    private const val OUTGOING_SENDER = "Thomas"
    private const val MESSAGE_COLUMNS =
        "id, contact_id, channel, conversation_key, sender, body, timestamp, " +
            "is_outgoing, is_read_locally, is_read_receipt_sent, " +
            "kind, ephemeral, state, media_sha256, media_path, media_msg_id, " +
            "reply_to_sender, reply_to_text, edit_history, edited_at, gateway_id, notification_timestamp, client_message_id"

    private val SYSTEM_NOISE_TITLES = setOf(
        "whatsapp",
        "telegram",
        "signal",
        "messages",
        "recent whatsapp messages",
        "whatsapp web",
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var dbHelper: RelayDbHelper? = null

    private val _contacts = MutableStateFlow<List<RelayContact>>(emptyList())
    val contacts: StateFlow<List<RelayContact>> = _contacts.asStateFlow()

    private val _messagesVersion = MutableStateFlow(0L)
    val messagesVersion: StateFlow<Long> = _messagesVersion.asStateFlow()

    private data class MatchedIdentity(
        val contactId: Long,
        val conversationKey: String,
        val identityId: Long,
        val phoneBlank: Boolean,
        val externalKeyBlank: Boolean,
    )

    @Synchronized
    fun init(context: Context) {
        if (dbHelper == null) {
            val um = context.applicationContext.getSystemService(UserManager::class.java)
            if (um != null && !um.isUserUnlocked) return
            dbHelper = RelayDbHelper(context.applicationContext).also { helper ->
                // Additive extensions keep the database readable by the previous APK.
                val db = helper.writableDatabase
                val columns = db.rawQuery("PRAGMA table_info(messages)", null).use { c ->
                    buildSet { while (c.moveToNext()) add(c.getString(1)) }
                }
                for (column in listOf("client_message_id", "dispatch_json")) {
                    if (column !in columns) db.execSQL("ALTER TABLE messages ADD COLUMN $column TEXT")
                }
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS message_client ON messages(client_message_id)")
                helper.writableDatabase.execSQL(
                    """UPDATE messages SET state=CASE state WHEN 'queued' THEN 'failed' ELSE 'unconfirmed' END
                       WHERE is_outgoing=1 AND (state='sending' OR (state='queued' AND dispatch_json IS NULL))"""
                )
            }
            refreshContacts()
            RelayOutbox.recover(context.applicationContext)
            RelayContactStars.start(context.applicationContext)
        }
    }

    internal fun awaitingReceipt(context: Context): List<RelayMessage> = db(context).rawQuery(
        "SELECT $MESSAGE_COLUMNS FROM messages WHERE state='unconfirmed' AND channel!='SMS' AND client_message_id IS NOT NULL ORDER BY id DESC LIMIT 50", null
    ).use { c -> buildList { while (c.moveToNext()) add(readMessageRow(c)) } }

    internal fun confirmReceipt(context: Context, m: RelayMessage, remote: String) {
        val changed = db(context).updateWithOnConflict("messages", ContentValues().apply {
            put("gateway_id", remote)
            put("state", if (m.mediaPath == null) "final" else "available")
            putNull("dispatch_json")
        }, "id=? AND client_message_id=? AND state='unconfirmed'",
            arrayOf(m.id.toString(), requireNotNull(m.clientId)), SQLiteDatabase.CONFLICT_IGNORE)
        if (changed > 0) publishSend(context, m.id)
    }

    internal fun queued(context: Context): List<Pair<RelayMessage,String>> =
        db(context).rawQuery("SELECT $MESSAGE_COLUMNS, dispatch_json FROM messages WHERE state='queued' AND dispatch_json IS NOT NULL ORDER BY id", null).use { c ->
            buildList { while (c.moveToNext()) add(readMessageRow(c) to c.getString(23)) }
        }

    private fun publishSend(context: Context, id: Long) {
        val message = getMessageById(context, id) ?: return
        RelayOutbox.publish(message)
        _contacts.update { contacts ->
            contacts.map { c ->
                if (c.id != message.contactId || (c.lastMessage?.timestamp ?: 0L) > message.timestamp) c
                else c.copy(lastMessage = message)
            }.sortedWith(compareBy<RelayContact> { it.isHidden }.thenByDescending { it.isPinned }
                .thenByDescending { it.lastMessage?.timestamp ?: 0L })
        }
    }

    private fun db(context: Context): SQLiteDatabase {
        init(context)
        return dbHelper!!.writableDatabase
    }

    internal fun notifyMessagesChanged() {
        refreshContacts()
        _messagesVersion.value = maxOf(_messagesVersion.value + 1L, System.currentTimeMillis())
    }

    @Synchronized
    internal fun recordCall(
        context: Context, channel: RelayChannel, caller: String, phone: String,
        external: String, label: String, timestamp: Long, gatewayId: String = "",
    ) {
        val database = db(context)
        if (gatewayId.isNotBlank() && database.rawQuery(
            "SELECT 1 FROM messages WHERE channel=? AND gateway_id=?", arrayOf(channel.code, gatewayId)
        ).use { it.moveToFirst() }) return
        val key = external.ifBlank { phone.ifBlank { caller } }
        val identity = database.rawQuery(
            """SELECT contact_id, conversation_key FROM identities WHERE channel=? AND
               (external_key=? OR conversation_key=? OR (?='' AND lower(raw_title)=lower(?)))
               ORDER BY (external_key=?) DESC, (conversation_key=?) DESC LIMIT 1""",
            arrayOf(channel.code, key, key, external, caller, key, key),
        ).use { if (it.moveToFirst()) it.getLong(0) to it.getString(1) else null }
        val cid = identity?.first ?: findOrCreateContactForIdentity(
            database, channel, key, caller, phone, external,
        )
        val missed = label.startsWith("Missed")
        val previous = database.rawQuery(
            """SELECT id, body FROM messages WHERE kind='call' AND contact_id=? AND channel=?
               AND (timestamp=? OR (body LIKE 'Incoming%' AND timestamp BETWEEN ? AND ?)
                    OR (ABS(timestamp-?)<=5000 AND ((?='' AND gateway_id IS NOT NULL)
                       OR (?<>'' AND gateway_id IS NULL))))
               ORDER BY timestamp DESC LIMIT 1""",
            arrayOf(cid.toString(), channel.code, timestamp.toString(),
                (timestamp - if (missed) 120_000L else 0L).toString(), timestamp.toString(), timestamp.toString(), gatewayId, gatewayId),
        ).use { if (it.moveToFirst()) it.getLong(0) to it.getString(1) else null }
        if (previous != null) {
            if (gatewayId.isNotBlank()) database.update("messages",
                ContentValues().apply { put("gateway_id", gatewayId) }, "id=? AND gateway_id IS NULL",
                arrayOf(previous.first.toString()))
            if (!missed || previous.second.startsWith("Missed")) return
            val updated = if (label == "Missed call") previous.second.replaceFirst("Incoming", "Missed") else label
            database.update("messages", ContentValues().apply { put("body", updated) },
                "id=?", arrayOf(previous.first.toString()))
        } else {
            database.insertOrThrow("messages", null, ContentValues().apply {
                put("contact_id", cid)
                put("channel", channel.code)
                put("conversation_key", identity?.second ?: key)
                put("sender", caller)
                put("body", label)
                put("timestamp", timestamp)
                put("kind", "call")
                if (gatewayId.isNotBlank()) put("gateway_id", gatewayId)
                put("is_read_receipt_sent", 1)
            })
        }
        notifyMessagesChanged()
    }

    /**
     * Ingests an incoming notification message and returns the resolved `contactId`
     * (or `-1L` if ignored because the message was blank).
     */
    @Synchronized
    fun ingestIncomingMessage(
        context: Context,
        channel: RelayChannel,
        conversationKey: String,
        rawTitle: String,
        sender: String,
        body: String,
        timestamp: Long,
        phoneOrHandle: String = "",
        externalKey: String = "",
        hasNotificationImage: Boolean = false,
        mediaPath: String? = null,
        mediaSha256: String? = null,
    ): Long {
        val hasLocalImage = !mediaPath.isNullOrBlank()
        val trimmedBody = body.trim()
        if ((trimmedBody.isEmpty() || trimmedBody.equals("null", ignoreCase = true) || trimmedBody.equals("none", ignoreCase = true)) &&
            !hasNotificationImage && !hasLocalImage
        ) return -1L
        val cleanTitle = sanitizeDisplayName(rawTitle).ifBlank { rawTitle.trim() }
        val cleanSender = sanitizeDisplayName(sender).ifBlank { cleanTitle }
        val database = db(context)
        val contactId = findOrCreateContactForIdentity(
            database = database,
            channel = channel,
            conversationKey = conversationKey,
            rawTitle = cleanTitle,
            phoneOrHandle = phoneOrHandle,
            externalKey = externalKey,
        )

        // A Telegram push may arrive seconds after provider time. Remember both
        // clocks so reposted MessagingStyle history cannot claim another message.
        val telegramText = channel == RelayChannel.TELEGRAM && !hasNotificationImage && !hasLocalImage &&
            RelayAttachments.classify(channel, body).kind == RelayAttachments.Kind.TEXT
        val existingRow = database.rawQuery(
            """SELECT id, media_path FROM messages WHERE contact_id=? AND channel=? AND is_outgoing=0
               AND body=? AND (ABS(COALESCE(notification_timestamp,timestamp) - ?) < 3000
                 OR (?='1' AND sender=? AND gateway_id IS NOT NULL AND notification_timestamp IS NULL
                     AND kind='text' AND timestamp BETWEEN ? AND ?))
               ORDER BY ABS(COALESCE(notification_timestamp,timestamp) - ?), id LIMIT 1""",
            arrayOf(contactId.toString(), channel.code, body, timestamp.toString(),
                if (telegramText) "1" else "0", cleanSender, (timestamp - TELEGRAM_PUSH_DELAY_MS).toString(),
                timestamp.toString(), timestamp.toString()),
        ).use { c ->
            if (c.moveToFirst()) c.getLong(0) to c.getString(1) else null
        }
        if (existingRow != null) {
            val (existingId, existingMediaPath) = existingRow
            if (telegramText) database.update("messages", ContentValues().apply {
                put("notification_timestamp", timestamp)
            }, "id=? AND notification_timestamp IS NULL", arrayOf(existingId.toString()))
            if (hasLocalImage && existingMediaPath.isNullOrBlank()) {
                val updateCv = ContentValues().apply {
                    put("kind", RelayAttachments.Kind.IMAGE.dbValue)
                    put("state", RelayAttachments.State.AVAILABLE.dbValue)
                    put("media_path", mediaPath)
                    if (!mediaSha256.isNullOrBlank()) put("media_sha256", mediaSha256)
                }
                database.update("messages", updateCv, "id=?", arrayOf(existingId.toString()))
                notifyMessagesChanged()
            }
            return contactId
        }

        val attachment = RelayAttachments.classify(
            channel = channel,
            text = body,
            hasNotificationImage = hasNotificationImage || hasLocalImage,
        )

        // Detect edited messages (same sender on the same channel updating a recent text message,
        // e.g. Signal reposting a notification with the edited text or MessagingStyle replacing text in-place).
        if (attachment.kind == RelayAttachments.Kind.TEXT && !hasLocalImage) {
            data class RecentRow(
                val id: Long,
                val body: String,
                val ts: Long,
                val editHistoryRaw: String?,
                val editedAt: Long?,
            )
            val recentCandidates = mutableListOf<RecentRow>()
            val windowStart = (timestamp - RelayEdits.EDIT_WINDOW_MS).coerceAtLeast(0L)
            val windowEnd = timestamp + RelayEdits.SAME_TS_TOLERANCE_MS
            database.rawQuery(
                "SELECT id, body, timestamp, edit_history, edited_at FROM messages " +
                    "WHERE contact_id=? AND channel=? AND is_outgoing=0 AND kind='text' " +
                    "AND LOWER(sender)=LOWER(?) AND timestamp BETWEEN ? AND ? " +
                    "ORDER BY timestamp DESC LIMIT 5",
                arrayOf(contactId.toString(), channel.code, cleanSender, windowStart.toString(), windowEnd.toString()),
            ).use { c ->
                while (c.moveToNext()) {
                    recentCandidates.add(
                        RecentRow(
                            id = c.getLong(0),
                            body = c.getString(1).orEmpty(),
                            ts = c.getLong(2),
                            editHistoryRaw = if (c.isNull(3)) null else c.getString(3),
                            editedAt = if (c.isNull(4)) null else c.getLong(4),
                        ),
                    )
                }
            }
            val editedTarget = recentCandidates.firstOrNull { cand ->
                RelayEdits.isLikelyEditOf(cand.body, body, timestamp - cand.ts)
            }
            if (editedTarget != null) {
                val updatedHistory = RelayEdits.appendVersion(
                    existing = RelayEdits.parseHistory(editedTarget.editHistoryRaw),
                    oldBody = editedTarget.body,
                    oldTimestamp = editedTarget.editedAt ?: editedTarget.ts,
                )
                val editCv = ContentValues().apply {
                    put("body", body)
                    put("edit_history", RelayEdits.serializeHistory(updatedHistory))
                    put("edited_at", timestamp)
                }
                database.update("messages", editCv, "id=?", arrayOf(editedTarget.id.toString()))
                notifyMessagesChanged()
                return contactId
            }
        }

        val cv = ContentValues().apply {
            put("contact_id", contactId)
            put("channel", channel.code)
            put("conversation_key", conversationKey)
            put("sender", cleanSender)
            put("body", body)
            put("timestamp", timestamp)
            if (telegramText) put("notification_timestamp", timestamp)
            put("is_outgoing", 0)
            put("is_read_locally", 0)
            put("is_read_receipt_sent", 0)
            put("kind", attachment.kind.dbValue)
            put("ephemeral", attachment.ephemeral.dbValue)
            put("state", attachment.state.dbValue)
            if (!mediaSha256.isNullOrBlank()) put("media_sha256", mediaSha256) else putNull("media_sha256")
            if (hasLocalImage) put("media_path", mediaPath) else putNull("media_path")
            putNull("media_msg_id")
        }
        database.insert("messages", null, cv)
        notifyMessagesChanged()

        // Mirror WhatsApp and SMS messages to Hindsight
        if (channel == RelayChannel.WHATSAPP || channel == RelayChannel.SMS) {
            scope.launch {
                try {
                    val secrets = PalomaConfig.load(context)
                    if (secrets.hindsightApiKey.isNotBlank() || secrets.orbrouterApiKey.isNotBlank()) {
                        PalomaMcpClients.hindsightRetain(
                            secrets = secrets,
                            content = "[${channel.label}] $sender ($rawTitle): $body",
                            contextTag = "relay-${channel.code.lowercase()}",
                        )
                    }
                } catch (_: Throwable) {
                }
            }
        }
        return contactId
    }

    /**
     * Inserts a sent or received SMS from Android's Telephony provider without triggering
     * remote read receipts or duplicating messages already ingested via notifications.
     */
    @Synchronized
    fun ingestSyncedSms(
        context: Context,
        phone: String,
        displayName: String,
        body: String,
        timestampMs: Long,
        alreadyRead: Boolean,
        outgoing: Boolean,
        providerId: Long,
        syncedThrough: Long,
    ): Long? {
        val cleanBody = body.trim()
        val digits = normalizePhoneDigits(phone)
        if (cleanBody.isEmpty() || phone.isBlank() || timestampMs <= 0L) return null

        val database = db(context)
        val title = displayName.trim().ifBlank { phone.trim() }
        val convKey = digits.ifBlank { phone.trim() }
        val contactId = findOrCreateContactForIdentity(
            database = database,
            channel = RelayChannel.SMS,
            conversationKey = convKey,
            rawTitle = title,
            phoneOrHandle = phone.trim(),
            externalKey = digits.ifBlank { phone.trim() },
        )

        // Claim a notification/legacy row only once. Rapid identical SMS have distinct provider IDs.
        val smsId = "sms:in:$timestampMs:$providerId"
        val existing = database.rawQuery(
            """SELECT id FROM messages WHERE contact_id=? AND channel='SMS' AND is_outgoing=?
               AND body=? AND state NOT IN ('queued','failed')
               AND (CASE WHEN state IN ('sending','unconfirmed') THEN
                   conversation_key=? AND timestamp BETWEEN ? AND ? ELSE ABS(timestamp - ?) <= 5000 END)
               AND (?='1' OR gateway_id IS NULL OR gateway_id=?)
               ORDER BY (gateway_id IS NOT NULL) DESC, ABS(timestamp - ?) LIMIT 1""",
            arrayOf(contactId.toString(), if (outgoing) "1" else "0", cleanBody, convKey,
                (timestampMs - 90000).toString(), (timestampMs + 1000).toString(), timestampMs.toString(),
                if (outgoing) "1" else "0", smsId, timestampMs.toString()),
        ).use { if (it.moveToFirst()) it.getLong(0) else null }
        if (existing != null) {
            if (outgoing && database.update("messages", ContentValues().apply { put("state", "final") },
                    "id=? AND state IN ('sending','unconfirmed')", arrayOf(existing.toString())) > 0) {
                notifyMessagesChanged()
            }
            if (!outgoing && timestampMs > syncedThrough) database.update("messages", ContentValues().apply { put("gateway_id", smsId) },
                "id=? AND gateway_id IS NULL", arrayOf(existing.toString()))
            return null
        }

        val readFlag = if (alreadyRead || outgoing) 1 else 0
        val cv = ContentValues().apply {
            put("contact_id", contactId)
            put("channel", RelayChannel.SMS.code)
            put("conversation_key", convKey)
            put("sender", if (outgoing) OUTGOING_SENDER else title)
            put("body", cleanBody)
            put("timestamp", timestampMs)
            put("is_outgoing", if (outgoing) 1 else 0)
            if (!outgoing) put("gateway_id", smsId)
            put("is_read_locally", readFlag)
            put("is_read_receipt_sent", readFlag)
            put("kind", RelayAttachments.Kind.TEXT.dbValue)
            put("ephemeral", RelayAttachments.Ephemeral.NONE.dbValue)
            put("state", RelayAttachments.State.FINAL.dbValue)
            putNull("media_sha256")
            putNull("media_path")
            putNull("media_msg_id")
        }
        database.insertOrThrow("messages", null, cv)
        return contactId
    }

    fun recordOutgoingMessage(
        context: Context,
        contactId: Long,
        channel: RelayChannel,
        conversationKey: String,
        body: String,
        replyToSender: String = "",
        replyToText: String = "",
        kind: RelayAttachments.Kind = RelayAttachments.Kind.TEXT,
        mediaPath: String? = null,
        newSmsRoute: RelayIdentity? = null,
        gatewayId: String = "",
        queued: Boolean = false,
        clientId: String? = null,
        dispatchJson: String? = null,
        pendingId: Long? = null,
        now: Long = System.currentTimeMillis(),
    ): Long {
        val database = db(context)

        val hasMedia = !mediaPath.isNullOrBlank()
        val cv = ContentValues().apply {
            if (clientId != null) put("client_message_id", clientId)
            if (dispatchJson != null) put("dispatch_json", dispatchJson)
            put("contact_id", contactId)
            put("channel", channel.code)
            put("conversation_key", conversationKey)
            put("sender", OUTGOING_SENDER)
            put("body", body)
            put("timestamp", now)
            if (gatewayId.isNotBlank()) put("gateway_id", gatewayId)
            put("is_outgoing", 1)
            put("is_read_locally", 1)
            put("is_read_receipt_sent", 1)
            put("kind", kind.dbValue)
            put("ephemeral", RelayAttachments.Ephemeral.NONE.dbValue)
            put("state", if (queued) "queued" else if (hasMedia) RelayAttachments.State.AVAILABLE.dbValue else RelayAttachments.State.FINAL.dbValue)
            putNull("media_sha256")
            if (hasMedia) put("media_path", mediaPath) else putNull("media_path")
            putNull("media_msg_id")
            if (replyToSender.isNotBlank()) put("reply_to_sender", replyToSender.trim()) else putNull("reply_to_sender")
            if (replyToText.isNotBlank()) put("reply_to_text", replyToText.trim().take(240)) else putNull("reply_to_text")
        }
        if (queued) {
            val id = database.insertOrThrow("messages", null, cv)
            publishSend(context, id)
            return id
        }
        if (newSmsRoute != null && channel == RelayChannel.SMS) {
            // The provider may already have reported this send. Preserve an existing SMS thread.
            database.execSQL(
                """INSERT INTO identities(contact_id, channel, conversation_key, raw_title, phone_or_handle, external_key)
                   SELECT ?, 'SMS', ?, ?, ?, ?
                   WHERE NOT EXISTS (SELECT 1 FROM identities WHERE channel='SMS' AND conversation_key=?)""",
                arrayOf<Any>(contactId, conversationKey, newSmsRoute.rawTitle, newSmsRoute.phoneOrHandle,
                    conversationKey, conversationKey),
            )
        }
        val id = pendingId ?: database.insertWithOnConflict("messages", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        if (pendingId != null) {
            // A client-keyed echo will already have promoted this row in place.
            val patch = ContentValues().apply {
                put("state", if (hasMedia) "available" else "final")
                putNull("dispatch_json")
                if (gatewayId.isNotBlank()) put("gateway_id", gatewayId)
            }
            val changed = database.updateWithOnConflict("messages", patch, "id=? AND state='sending'",
                arrayOf(id.toString()), SQLiteDatabase.CONFLICT_IGNORE)
            if (changed == 0 && gatewayId.isNotBlank()) database.execSQL(
                """DELETE FROM messages WHERE id=? AND state='sending' AND EXISTS
                   (SELECT 1 FROM messages WHERE channel=? AND gateway_id=? AND is_outgoing=1)""",
                arrayOf<Any>(id, channel.code, gatewayId),
            )
        }
        database.execSQL(
            """UPDATE messages SET is_read_locally=1, is_read_receipt_sent=1
               WHERE contact_id=? AND channel=? AND is_outgoing=0 AND timestamp<=?""",
            arrayOf<Any>(contactId, channel.code, now),
        )
        if (pendingId != null) publishSend(context, id) else notifyMessagesChanged()
        return id
    }

    internal fun retryFailed(context: Context, id: Long): String? {
        val database = db(context)
        if (database.update("messages", ContentValues().apply { put("state", "queued") },
            "id=? AND state='failed' AND dispatch_json IS NOT NULL", arrayOf(id.toString())) != 1) return null
        publishSend(context, id)
        return database.rawQuery("SELECT dispatch_json FROM messages WHERE id=?", arrayOf(id.toString()))
            .use { if (it.moveToFirst()) it.getString(0) else null }
    }

    internal fun transitionSend(context: Context, id: Long, state: RelayAttachments.State): Boolean {
        val expected = if (state == RelayAttachments.State.SENDING) "queued" else "sending"
        val changed = db(context).update("messages", ContentValues().apply { put("state", state.dbValue) },
            "id=? AND state=?", arrayOf(id.toString(), expected))
        if (changed > 0) publishSend(context, id)
        return changed > 0
    }

    /**
     * Deduplicates a contact's identities to at most one canonical identity per [RelayChannel].
     * A single contact can accumulate multiple rows for the same channel (e.g. a notification-ingested
     * row with a display-title key plus a Spark-synced row with a canonical JID/UUID/phone).
     */
    fun canonicalIdentitiesByChannel(
        identities: List<RelayIdentity>,
        lastMessage: RelayMessage? = null,
    ): List<RelayIdentity> {
        if (identities.size <= 1) return identities
        fun score(id: RelayIdentity): Int {
            var s = 0
            val ext = id.externalKey.trim()
            val conv = id.conversationKey.trim()
            val phone = id.phoneOrHandle.trim()
            when (id.channel) {
                RelayChannel.WHATSAPP -> {
                    when {
                        ext.endsWith("@s.whatsapp.net", ignoreCase = true) -> s += 100
                        ext.endsWith("@g.us", ignoreCase = true) -> s += 95
                        ext.endsWith("@lid", ignoreCase = true) -> s += 90
                        ext.isNotBlank() -> s += 30
                    }
                    if (phone.isNotBlank()) s += 20
                }
                RelayChannel.SIGNAL -> {
                    when {
                        ext.startsWith("group:", ignoreCase = true) -> s += 100
                        ext.contains("-") && ext.length >= 20 -> s += 95 // Signal UUID
                        ext.startsWith("+") || ext.count(Char::isDigit) >= 9 -> s += 90
                        ext.isNotBlank() -> s += 10
                    }
                    if (phone.isNotBlank()) s += 20
                }
                RelayChannel.TELEGRAM -> {
                    when {
                        ext.startsWith("tg:100", ignoreCase = true) -> s += 100
                        ext.startsWith("tg:", ignoreCase = true) -> s += 85
                        ext.isNotBlank() -> s += 20
                    }
                    if (conv.equals(ext, ignoreCase = true) && ext.isNotBlank()) s += 10
                    if (phone.isNotBlank()) s += 10
                }
                RelayChannel.SMS -> {
                    if (phone.isNotBlank()) s += 50
                    if (!conv.startsWith("com.google.android.apps.messaging:", ignoreCase = true)) s += 40
                    if (ext.isNotBlank() && ext.any { !it.isDigit() || ext.length >= 4 }) s += 15
                }
            }
            if (lastMessage != null && lastMessage.channel == id.channel && lastMessage.conversationKey == id.conversationKey) {
                s += 2
            }
            return s
        }
        val grouped = LinkedHashMap<RelayChannel, MutableList<RelayIdentity>>()
        for (id in identities) {
            grouped.getOrPut(id.channel) { mutableListOf() }.add(id)
        }
        return grouped.values.map { list ->
            list.maxWith(compareBy<RelayIdentity> { score(it) }.thenBy { it.id })
        }
    }

    /**
     * Reconciles gateway messages with notification rows and local outgoing SMS.
     *
     * Matching priority:
     * 1. Exact `external_key` / `conversation_key` / Telegram numeric ID on the same channel.
     * 2. Phone digits (trailing 8 digits from `chatPhone` or non-LID `chatJid`).
     * 3. Normalized contact `display_name` / `raw_title` matching `chatName`.
     * 4. Cross-channel match on phone digits or exact display name.
     */
    @Synchronized
    fun insertSyncedMessage(
        context: Context,
        channel: RelayChannel = RelayChannel.WHATSAPP,
        chatJid: String,
        chatPhone: String = "",
        chatName: String = "",
        sender: String,
        body: String,
        timestampMs: Long,
        replyToSender: String = "",
        replyToText: String = "",
        refresh: Boolean = true,
        fromMe: Boolean = true,
        gatewayId: String = "",
        historical: Boolean = false,
        clientId: String = "",
    ): Boolean {
        val cleanBody = body.trim()
        if (cleanBody.isEmpty() ||
            cleanBody.equals("null", ignoreCase = true) ||
            cleanBody.equals("none", ignoreCase = true) ||
            chatJid.isBlank() ||
            timestampMs <= 0L
        ) return false

        val cleanChatJid = chatJid.trim()
        val cleanChatName = sanitizeDisplayName(chatName)
        val isGroup = cleanChatJid.endsWith("@g.us") || cleanChatJid.startsWith("group:")
        val phoneDigits = if (isGroup) "" else normalizePhoneDigits(chatPhone).ifBlank {
            // Only extract phone digits from chatJid if it is NOT a WhatsApp @lid or Telegram tg: id
            if (cleanChatJid.endsWith("@lid", ignoreCase = true) ||
                cleanChatJid.startsWith("tg:", ignoreCase = true) ||
                cleanChatJid.startsWith("group:", ignoreCase = true)
            ) {
                ""
            } else {
                normalizePhoneDigits(cleanChatJid)
            }
        }
        val tgChatId = if (channel == RelayChannel.TELEGRAM) extractTelegramChatId(cleanChatJid) else null

        val database = db(context)
        var inserted = false

        database.beginTransaction()
        try {
            val remoteId = gatewayId.trim().ifEmpty { null }
            if (fromMe && clientId.isNotBlank() && remoteId != null) {
                val confirmed = database.compileStatement("""UPDATE messages SET gateway_id=?,
                    state=CASE WHEN media_path IS NULL THEN 'final' ELSE 'available' END, dispatch_json=NULL
                    WHERE client_message_id=? AND channel=? AND is_outgoing=1 AND gateway_id IS NULL""").use {
                    it.bindString(1, remoteId)
                    it.bindString(2, clientId)
                    it.bindString(3, channel.code)
                    it.executeUpdateDelete()
                }
                if (confirmed > 0 || database.rawQuery(
                        "SELECT 1 FROM messages WHERE client_message_id=?", arrayOf(clientId)
                    ).use { it.moveToFirst() }) {
                    database.setTransactionSuccessful()
                    return confirmed > 0
                }
            }
            val alias = if (fromMe && channel == RelayChannel.TELEGRAM && remoteId != null) {
                val mid = remoteId.substringAfterLast(':')
                when {
                    remoteId.startsWith("tg:out:") -> "$cleanChatJid:$mid"
                    remoteId == "$cleanChatJid:$mid" -> "tg:out:$mid"
                    else -> remoteId
                }
            } else remoteId
            if (remoteId != null && database.rawQuery(
                    "SELECT 1 FROM messages WHERE channel=? AND gateway_id IN (?,?)",
                    arrayOf(channel.code, remoteId, alias ?: remoteId),
                ).use { it.moveToFirst() }
            ) {
                database.setTransactionSuccessful()
                return false
            }
            val direct = database.rawQuery(
                """SELECT contact_id, conversation_key, id, phone_or_handle, external_key FROM identities
                   WHERE channel=? AND (external_key=? OR conversation_key=?) LIMIT 1""",
                arrayOf(channel.code, cleanChatJid, cleanChatJid),
            ).use { c ->
                if (!c.moveToFirst()) null else MatchedIdentity(c.getLong(0), c.getString(1), c.getLong(2),
                    c.getString(3).isNullOrBlank(), c.getString(4).isNullOrBlank())
            }
            val contactNamesById = mutableMapOf<Long, String>()
            if (direct == null) database.rawQuery("SELECT id, display_name FROM contacts", null).use { c ->
                while (c.moveToNext()) {
                    contactNamesById[c.getLong(0)] = c.getString(1).orEmpty().trim()
                }
            }

            var exactKeyMatch: MatchedIdentity? = direct
            var phoneMatch: MatchedIdentity? = null
            var nameMatch: MatchedIdentity? = null
            var crossChannelContactId: Long? = null

            if (direct == null) database.rawQuery(
                "SELECT id, contact_id, channel, conversation_key, raw_title, phone_or_handle, external_key FROM identities",
                null,
            ).use { c ->
                while (c.moveToNext()) {
                    val idRowId = c.getLong(0)
                    val cid = c.getLong(1)
                    val chCode = c.getString(2)
                    val convKey = c.getString(3).orEmpty()
                    val rawTitle = c.getString(4).orEmpty()
                    val phoneOrHandle = c.getString(5).orEmpty()
                    val extKey = c.getString(6).orEmpty()

                    val sameChannel = chCode == channel.code

                    val extKeyMatches = (extKey.isNotBlank() && extKey.equals(cleanChatJid, ignoreCase = true)) ||
                        convKey.equals(cleanChatJid, ignoreCase = true) ||
                        (tgChatId != null && (
                            extractTelegramChatId(extKey) == tgChatId ||
                                extractTelegramChatId(convKey) == tgChatId
                            ))

                    val idPhoneMatches = phoneDigits.isNotEmpty() && (
                        phoneDigitsMatch(phoneDigits, normalizePhoneDigits(phoneOrHandle)) ||
                            phoneDigitsMatch(phoneDigits, normalizePhoneDigits(extKey)) ||
                            (!looksLikeBase64Hash(convKey) && phoneDigitsMatch(phoneDigits, normalizePhoneDigits(convKey))) ||
                            (isBarePhoneNumber(rawTitle) && phoneDigitsMatch(phoneDigits, normalizePhoneDigits(rawTitle)))
                        )

                    val contactDisp = contactNamesById[cid].orEmpty()
                    val nameMatches = cleanChatName.isNotBlank() &&
                        !cleanChatName.equals(OUTGOING_SENDER, ignoreCase = true) &&
                        (
                            cleanChatName.equals(rawTitle.trim(), ignoreCase = true) ||
                                cleanChatName.equals(contactDisp, ignoreCase = true)
                            )

                    if (sameChannel) {
                        val candidate = MatchedIdentity(
                            contactId = cid,
                            conversationKey = convKey,
                            identityId = idRowId,
                            phoneBlank = phoneOrHandle.isBlank(),
                            externalKeyBlank = extKey.isBlank(),
                        )
                        if (extKeyMatches && exactKeyMatch == null) {
                            exactKeyMatch = candidate
                        } else if (idPhoneMatches && phoneMatch == null) {
                            phoneMatch = candidate
                        } else if (nameMatches && nameMatch == null) {
                            nameMatch = candidate
                        }
                    } else if (crossChannelContactId == null && (idPhoneMatches || nameMatches)) {
                        crossChannelContactId = cid
                    }
                }
            }

            // Fallback: check contacts table directly by display_name if no identity matched
            if (exactKeyMatch == null && phoneMatch == null && nameMatch == null && crossChannelContactId == null &&
                cleanChatName.isNotBlank() && !cleanChatName.equals(OUTGOING_SENDER, ignoreCase = true)
            ) {
                crossChannelContactId = contactNamesById.entries
                    .firstOrNull { (_, name) -> name.equals(cleanChatName, ignoreCase = true) }
                    ?.key
            }

            val existingMatch = exactKeyMatch ?: phoneMatch ?: nameMatch
            val contactId: Long
            val resolvedConversationKey: String

            if (existingMatch != null) {
                contactId = existingMatch.contactId
                resolvedConversationKey = existingMatch.conversationKey
                val updateCv = ContentValues()
                if (existingMatch.phoneBlank && phoneDigits.isNotEmpty()) {
                    updateCv.put("phone_or_handle", phoneDigits)
                }
                if (existingMatch.externalKeyBlank && cleanChatJid.isNotEmpty()) {
                    updateCv.put("external_key", cleanChatJid)
                }
                if (updateCv.size() > 0) {
                    database.update("identities", updateCv, "id=?", arrayOf(existingMatch.identityId.toString()))
                }
            } else {
                val displayName = resolveOutgoingDisplayName(
                    chatName = cleanChatName,
                    chatPhone = phoneDigits,
                    sender = if (isGroup) "" else sender,
                    chatJid = cleanChatJid,
                )
                contactId = crossChannelContactId ?: run {
                    val contactCv = ContentValues().apply { put("display_name", displayName) }
                    database.insert("contacts", null, contactCv)
                }
                resolvedConversationKey = cleanChatJid
                val idCv = ContentValues().apply {
                    put("contact_id", contactId)
                    put("channel", channel.code)
                    put("conversation_key", resolvedConversationKey)
                    put("raw_title", displayName)
                    put("phone_or_handle", phoneDigits)
                    put("external_key", cleanChatJid)
                }
                database.insert("identities", null, idCv)
            }

            // Claim a notification at most once. Two distinct gateway IDs are two
            // messages even if the body and provider timestamp are identical.
            val direction = if (fromMe) 1 else 0
            val telegramIncoming = !fromMe && channel == RelayChannel.TELEGRAM && remoteId != null
            val matchedRow = database.rawQuery(
                """SELECT id, timestamp, state FROM messages WHERE contact_id=? AND channel=? AND is_outgoing=?
                   AND kind!='call' AND body=? AND ?='' AND (client_message_id IS NULL OR channel='SMS' OR state='unconfirmed') AND state NOT IN ('queued','failed')
                   AND ((state NOT IN ('sending','unconfirmed') AND
                         (timestamp BETWEEN ? AND ? OR edited_at BETWEEN ? AND ?
                          OR (?='1' AND sender=? AND kind='text' AND timestamp BETWEEN ? AND ?))) OR
                        (state IN ('sending','unconfirmed') AND conversation_key=? AND timestamp BETWEEN ? AND ?))
                   AND (gateway_id IS NULL OR ?='') ORDER BY ABS(timestamp - ?), id LIMIT 1""",
                arrayOf(contactId.toString(), channel.code, direction.toString(), cleanBody, clientId,
                    (timestampMs - 5000).toString(), (timestampMs + 5000).toString(),
                    (timestampMs - 5000).toString(), (timestampMs + 5000).toString(),
                    if (telegramIncoming) "1" else "0", sanitizeDisplayName(sender).ifBlank { cleanChatName },
                    timestampMs.toString(), (timestampMs + TELEGRAM_PUSH_DELAY_MS).toString(),
                    resolvedConversationKey, (timestampMs - 90000).toString(), (timestampMs + 2000).toString(),
                    remoteId.orEmpty(), timestampMs.toString()),
            ).use { if (it.moveToFirst()) Triple(it.getLong(0), it.getLong(1), it.getString(2)) else null }
            if (matchedRow != null) {
                val (rowId, localTimestamp, state) = matchedRow
                val confirmed = fromMe && state in setOf("sending", "unconfirmed")
                val patch = ContentValues().apply {
                    if (confirmed) put("state", "final")
                    if (remoteId != null) put("gateway_id", remoteId)
                    // Preserve subsecond notification ordering unless repairing a folded edit.
                    if (!fromMe && remoteId != null && localTimestamp / 1000 != timestampMs / 1000) {
                        put("timestamp", timestampMs)
                    }
                    if (replyToText.isNotBlank()) {
                        put("reply_to_text", replyToText.trim())
                        put("reply_to_sender", replyToSender.trim())
                    }
                }
                if (patch.size() > 0) database.update("messages", patch, "id=?", arrayOf(rowId.toString()))
                inserted = confirmed || replyToText.isNotBlank() || (!fromMe && remoteId != null)
            } else {
                val attachment = RelayAttachments.classify(channel, cleanBody)
                val cv = ContentValues().apply {
                    put("contact_id", contactId)
                    put("channel", channel.code)
                    put("conversation_key", resolvedConversationKey)
                    put("sender", if (fromMe) OUTGOING_SENDER else sanitizeDisplayName(sender).ifBlank { cleanChatName })
                    if (remoteId != null) put("gateway_id", remoteId)
                    if (fromMe && clientId.isNotBlank()) put("client_message_id", clientId)
                    put("body", cleanBody)
                    put("timestamp", timestampMs)
                    put("is_outgoing", direction)
                    put("is_read_locally", if (fromMe || historical) 1 else 0)
                    put("is_read_receipt_sent", direction)
                    put("kind", attachment.kind.dbValue)
                    put("ephemeral", attachment.ephemeral.dbValue)
                    put("state", attachment.state.dbValue)
                    putNull("media_sha256")
                    putNull("media_path")
                    putNull("media_msg_id")
                    if (replyToSender.isNotBlank()) put("reply_to_sender", replyToSender.trim()) else putNull("reply_to_sender")
                    if (replyToText.isNotBlank()) put("reply_to_text", replyToText.trim()) else putNull("reply_to_text")
                }
                database.insertOrThrow("messages", null, cv)
                inserted = true
            }
            // Sending a message from another device proves earlier incoming messages on this thread were already read.
            if (fromMe) database.execSQL(
                "UPDATE messages SET is_read_locally=1, is_read_receipt_sent=1 " +
                    "WHERE contact_id=? AND channel=? AND is_outgoing=0 AND timestamp <= ? " +
                    "AND (is_read_locally=0 OR is_read_receipt_sent=0)",
                arrayOf(contactId.toString(), channel.code, timestampMs.toString()),
            )
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }

        if (inserted && refresh) {
            notifyMessagesChanged()
        }
        return inserted
    }

    /**
     * Marks incoming messages as read locally and remotely when the source messaging app itself
     * dismisses its notification (`REASON_APP_CANCEL` — user read the chat in the official app or on Desktop).
     */
    fun markReadRemotelyByIdentity(
        context: Context,
        channel: RelayChannel,
        conversationKey: String,
        externalKey: String,
        rawTitle: String,
        upToTimestampMs: Long,
    ): Boolean {
        val database = db(context)
        val contactId = findContactIdByChannelHint(
            database = database,
            channel = channel,
            chatJid = externalKey.ifBlank { conversationKey },
            chatName = rawTitle,
            conversationKey = conversationKey,
        ) ?: return false

        val cv = ContentValues().apply {
            put("is_read_locally", 1)
            put("is_read_receipt_sent", 1)
        }
        val updated = database.update(
            "messages",
            cv,
            "contact_id=? AND channel=? AND is_outgoing=0 AND timestamp <= ? AND (is_read_locally=0 OR is_read_receipt_sent=0)",
            arrayOf(contactId.toString(), channel.code, upToTimestampMs.toString()),
        )
        if (updated > 0) {
            notifyMessagesChanged()
            return true
        }
        return false
    }

    private fun findContactIdByChannelHint(
        database: SQLiteDatabase,
        channel: RelayChannel,
        chatJid: String,
        chatName: String,
        conversationKey: String = "",
    ): Long? {
        val cleanJid = chatJid.trim()
        val cleanConv = conversationKey.trim()
        val cleanName = chatName.trim()
        val tgId = if (channel == RelayChannel.TELEGRAM) extractTelegramChatId(cleanJid) else null

        if (cleanConv.isNotBlank()) {
            database.rawQuery(
                "SELECT contact_id FROM identities WHERE channel=? AND conversation_key=? LIMIT 1",
                arrayOf(channel.code, cleanConv),
            ).use { if (it.moveToFirst()) return it.getLong(0) }
        }
        if (cleanJid.isNotBlank()) {
            database.rawQuery(
                "SELECT contact_id, external_key, conversation_key FROM identities WHERE channel=?",
                arrayOf(channel.code),
            ).use { c ->
                while (c.moveToNext()) {
                    val cid = c.getLong(0)
                    val ext = c.getString(1).orEmpty()
                    val conv = c.getString(2).orEmpty()
                    if (ext.equals(cleanJid, ignoreCase = true) || conv.equals(cleanJid, ignoreCase = true)) {
                        return cid
                    }
                    if (tgId != null && (extractTelegramChatId(ext) == tgId || extractTelegramChatId(conv) == tgId)) {
                        return cid
                    }
                }
            }
        }
        if (cleanName.isNotBlank()) {
            database.rawQuery(
                "SELECT id FROM contacts WHERE LOWER(display_name)=LOWER(?) LIMIT 1",
                arrayOf(cleanName),
            ).use { if (it.moveToFirst()) return it.getLong(0) }
        }
        return null
    }

    internal fun isBarePhoneNumber(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.isEmpty() || trimmed.contains('@')) return true
        val stripped = trimmed.filter { it !in "+- ()._" }
        return stripped.isNotEmpty() && stripped.all { it.isDigit() }
    }

    internal fun resolveOutgoingDisplayName(
        chatName: String = "",
        chatPhone: String = "",
        sender: String = "",
        chatJid: String,
    ): String {
        val cleanName = chatName.trim()
        if (cleanName.isNotEmpty() && !cleanName.equals(OUTGOING_SENDER, ignoreCase = true) && !isBarePhoneNumber(cleanName)) {
            return cleanName
        }
        if (chatPhone.isNotBlank()) return "+$chatPhone"
        val cleanSender = sender.trim()
        if (cleanSender.isNotEmpty() &&
            !cleanSender.equals(OUTGOING_SENDER, ignoreCase = true) &&
            !isBarePhoneNumber(cleanSender)
        ) {
            return cleanSender
        }
        val digits = normalizePhoneDigits(chatJid)
        return digits.ifBlank { chatJid.substringBefore('@').ifBlank { chatJid } }
    }

    fun updateContactAvatarPath(context: Context, contactId: Long, avatarPath: String) {
        if (contactId <= 0L || avatarPath.isBlank()) return
        val database = db(context)
        val cv = ContentValues().apply { put("avatar_path", avatarPath) }
        database.update("contacts", cv, "id=?", arrayOf(contactId.toString()))
        notifyMessagesChanged()
    }

    fun deleteContact(context: Context, contactId: Long) {
        val database = db(context)
        var avatarToDelete: String? = null
        database.rawQuery("SELECT avatar_path FROM contacts WHERE id=? LIMIT 1", arrayOf(contactId.toString())).use { c ->
            if (c.moveToFirst()) avatarToDelete = c.getString(0)
        }
        database.beginTransaction()
        try {
            database.execSQL("DELETE FROM messages WHERE contact_id=?", arrayOf(contactId.toString()))
            database.execSQL("DELETE FROM identities WHERE contact_id=?", arrayOf(contactId.toString()))
            database.execSQL("DELETE FROM contacts WHERE id=?", arrayOf(contactId.toString()))
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
        avatarToDelete?.takeIf { it.isNotBlank() }?.let { runCatching { File(it).delete() } }
        notifyMessagesChanged()
    }

    /** Removes bogus system-notification contacts (e.g. "WhatsApp", "Telegram", "Recent WhatsApp messages"). */
    fun purgeSystemNoiseContacts(context: Context): Int {
        val database = db(context)
        val toRemove = mutableListOf<Long>()
        database.rawQuery("SELECT id, display_name FROM contacts", null).use { c ->
            while (c.moveToNext()) {
                val cid = c.getLong(0)
                val name = c.getString(1).orEmpty().trim().lowercase()
                if (name in SYSTEM_NOISE_TITLES || name.startsWith("recent whatsapp")) {
                    toRemove.add(cid)
                }
            }
        }
        if (toRemove.isEmpty()) return 0
        database.beginTransaction()
        try {
            for (cid in toRemove) {
                database.execSQL("DELETE FROM messages WHERE contact_id=?", arrayOf(cid.toString()))
                database.execSQL("DELETE FROM identities WHERE contact_id=?", arrayOf(cid.toString()))
                database.execSQL("DELETE FROM contacts WHERE id=?", arrayOf(cid.toString()))
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
        notifyMessagesChanged()
        return toRemove.size
    }

    internal fun refreshTelegramTitle(context: Context, jid: String, name: String, timestamp: Long): Boolean {
        val title = sanitizeDisplayName(name)
        if (!jid.startsWith("tg:") || title.isBlank() || title == jid || title == OUTGOING_SENDER) return false
        if (contacts.value.none { it.displayName != title && it.identities.singleOrNull()?.externalKey == jid }) return false
        val database = db(context)
        database.beginTransaction()
        try {
            val contact = database.rawQuery(
                """SELECT c.id FROM identities i JOIN contacts c ON c.id=i.contact_id
                   WHERE i.channel='TG' AND i.external_key=? AND i.raw_title<>?
                     AND c.display_name=i.raw_title
                     AND NOT EXISTS (SELECT 1 FROM identities j WHERE j.contact_id=c.id AND j.id<>i.id)
                     AND NOT EXISTS (SELECT 1 FROM messages m
                         WHERE m.contact_id=c.id AND m.is_outgoing=0 AND m.timestamp>?)""",
                arrayOf(jid, title, timestamp.toString()),
            ).use { if (it.moveToFirst()) it.getString(0) else null } ?: return false
            database.execSQL("UPDATE contacts SET display_name=? WHERE id=?", arrayOf(title, contact))
            database.execSQL("UPDATE identities SET raw_title=? WHERE contact_id=?", arrayOf(title, contact))
            database.setTransactionSuccessful()
            return true
        } finally {
            database.endTransaction()
        }
    }

    /** Only enrich exact chat matches. A display name alone cannot identify an SMS recipient. */
    fun fillChatPhone(context: Context, channel: RelayChannel, chatKey: String, phone: String): Boolean {
        if (channel == RelayChannel.SMS || phone.isBlank() || chatKey.isBlank()) return false
        val address = directSmsNumber(RelayIdentity(0, 0, channel, chatKey, "", phone, chatKey)) ?: return false
        val values = ContentValues().apply { put("phone_or_handle", address) }
        return db(context).update("identities", values,
            "channel=? AND phone_or_handle='' AND (conversation_key=? OR external_key=?)",
            arrayOf(channel.code, chatKey, chatKey)) > 0
    }

    fun updateIdentityExternalKey(context: Context, identityId: Long, externalKey: String) {
        if (identityId <= 0L || externalKey.isBlank()) return
        val database = db(context)
        val cv = ContentValues().apply { put("external_key", externalKey) }
        database.update("identities", cv, "id=? AND (external_key IS NULL OR external_key='')", arrayOf(identityId.toString()))
    }

    fun getUnreadLocalMessageIds(context: Context, contactId: Long): Set<Long> {
        val database = db(context)
        val out = HashSet<Long>()
        database.rawQuery(
            "SELECT id FROM messages WHERE contact_id=? AND is_outgoing=0 AND is_read_locally=0",
            arrayOf(contactId.toString()),
        ).use { c ->
            while (c.moveToNext()) out.add(c.getLong(0))
        }
        return out
    }

    // Keep local row IDs until the gateway ID is attached to a notification.
    // Initial historical inserts are deliberately excluded from the outbox.
    internal fun readSyncRows(context: Context): List<Pair<String, Boolean>> = buildList {
        db(context).rawQuery(
            """SELECT m.gateway_id, p.message_id IS NOT NULL FROM messages m
               LEFT JOIN relay_pending_reads p ON m.id=p.message_id
               WHERE m.is_outgoing=0 AND length(m.gateway_id) BETWEEN 1 AND 512
               AND (m.is_read_locally=0 OR p.message_id IS NOT NULL)
               ORDER BY p.message_id IS NOT NULL DESC, m.id DESC""", null,
        ).use { c ->
            while (c.moveToNext()) add(c.getString(0) to (c.getInt(1) != 0))
        }
    }

    internal fun applyReadSync(context: Context, sent: List<String>, matched: List<String>) {
        if (sent.isEmpty() && matched.isEmpty()) return
        val database = db(context)
        val changed = mutableSetOf<Long>()
        database.beginTransaction()
        try {
            if (matched.isNotEmpty()) {
                val keys = matched.joinToString(",") { "?" }
                val where = "is_outgoing=0 AND is_read_locally=0 AND gateway_id IN ($keys)"
                database.rawQuery("SELECT DISTINCT contact_id FROM messages WHERE $where", matched.toTypedArray()).use { c ->
                    while (c.moveToNext()) changed.add(c.getLong(0))
                }
                database.execSQL("UPDATE messages SET is_read_locally=1 WHERE $where", matched.toTypedArray())
            }
            // Remove imported reads too, so they never bounce back to the server.
            val done = sent + matched
            database.execSQL(
                """DELETE FROM relay_pending_reads WHERE message_id IN
                   (SELECT id FROM messages WHERE gateway_id IN (${done.joinToString(",") { "?" }}))""",
                done.toTypedArray(),
            )
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
        if (changed.isNotEmpty()) notifyMessagesChanged()
        for (id in changed) {
            if (getUnreadLocalMessageIds(context, id).isEmpty()) RelayNotificationPoster.cancelForContact(context, id)
            else RelayNotificationPoster.refreshIfActive(context, id)
        }
    }

    internal fun markVisible(context: Context, contactId: Long, ids: List<Long>) {
        if (ids.isEmpty()) return
        val changed = db(context).update(
            "messages", ContentValues().apply { put("is_read_locally", 1) },
            """contact_id=? AND is_read_locally=0 AND is_outgoing=0
               AND id IN (${ids.joinToString(",") { "?" }})""",
            (listOf(contactId) + ids).map { it.toString() }.toTypedArray(),
        )
        if (changed > 0) notifyMessagesChanged()
    }

    fun markReadLocally(context: Context, contactId: Long) {
        val database = db(context)
        database.execSQL(
            "UPDATE messages SET is_read_locally=1 WHERE contact_id=? AND is_read_locally=0",
            arrayOf(contactId.toString()),
        )
        notifyMessagesChanged()
    }

    fun markReadReceiptSent(context: Context, contactId: Long) {
        val database = db(context)
        database.execSQL(
            "UPDATE messages SET is_read_locally=1, is_read_receipt_sent=1 WHERE contact_id=?",
            arrayOf(contactId.toString()),
        )
        notifyMessagesChanged()
    }

    fun setContactPinned(context: Context, contactId: Long, pinned: Boolean, syncRemote: Boolean = true) {
        val database = db(context)
        val cv = ContentValues().apply { put("is_pinned", if (pinned) 1 else 0) }
        database.update("contacts", cv, "id=?", arrayOf(contactId.toString()))
        notifyMessagesChanged()
        if (syncRemote) {
            val contact = contacts.value.firstOrNull { it.id == contactId }
            if (contact != null) {
                val canonical = canonicalIdentitiesByChannel(contact.identities, contact.lastMessage)
                val id = canonical.firstOrNull()
                val ext = id?.externalKey?.ifBlank { id.conversationKey }.orEmpty().trim()
                val ch = id?.channel?.code.orEmpty()
                val favKey = if (ext.isNotEmpty() && ch.isNotEmpty()) "${ch.lowercase()}:${ext.lowercase()}" else "name:${contact.displayName.trim().lowercase()}"
                val phoneDigits = canonical.firstNotNullOfOrNull { it.phoneOrHandle.filter(Char::isDigit).takeIf { d -> d.length >= 9 } }.orEmpty()
                RelayTextSync.pushFavoriteAsync(
                    context = context,
                    favKey = favKey,
                    pinned = pinned,
                    channel = ch,
                    displayName = contact.displayName,
                    phoneDigits = phoneDigits,
                )
            }
        }
    }

    data class FavoriteDescriptor(
        val favKey: String,
        val channel: String,
        val displayName: String,
        val phoneDigits: String,
    )

    fun listPinnedFavoriteDescriptors(): List<FavoriteDescriptor> {
        return contacts.value.filter { it.isPinned }.map { contact ->
            val canonical = canonicalIdentitiesByChannel(contact.identities)
            val id = canonical.firstOrNull()
            val ext = id?.externalKey?.trim()?.takeIf { it.isNotEmpty() }
                ?: id?.conversationKey?.trim().orEmpty()
            val ch = id?.channel?.code.orEmpty()
            val favKey = if (ext.isNotEmpty() && ch.isNotEmpty()) {
                "${ch.lowercase()}:${ext.lowercase()}"
            } else {
                "name:${contact.displayName.trim().lowercase()}"
            }
            val phoneDigits = canonical.firstNotNullOfOrNull {
                it.phoneOrHandle.filter(Char::isDigit).takeIf { d -> d.length >= 9 }
            }.orEmpty()
            FavoriteDescriptor(
                favKey = favKey,
                channel = ch,
                displayName = contact.displayName,
                phoneDigits = phoneDigits,
            )
        }
    }

    fun applyRemoteFavorite(
        context: Context,
        favKey: String,
        displayName: String,
        phoneDigits: String,
        pinned: Boolean,
    ): Boolean {
        val fk = favKey.trim().lowercase()
        val dn = displayName.trim().lowercase()
        val p9 = phoneDigits.filter(Char::isDigit).let { if (it.length >= 9) it.takeLast(9) else "" }
        val match = contacts.value.firstOrNull { c ->
            c.identities.any { id ->
                val ch = id.channel.code.lowercase()
                val ext = id.externalKey.trim().lowercase()
                val conv = id.conversationKey.trim().lowercase()
                fk.isNotEmpty() && (fk == "$ch:$ext" || fk == "$ch:$conv" || fk == ext || fk == conv)
            } || (p9.isNotEmpty() && c.identities.any { id ->
                val d = id.phoneOrHandle.filter(Char::isDigit)
                d.length >= 9 && d.takeLast(9) == p9
            }) || (dn.isNotEmpty() && c.displayName.trim().lowercase() == dn)
        } ?: return false
        if (match.isPinned == pinned) return false
        setContactPinned(context, match.id, pinned, syncRemote = false)
        return true
    }

    // Signed edit time keeps unhide operations through disconnected peer sync.
    fun setHidden(context: Context, contactId: Long, hidden: Boolean) {
        db(context).execSQL(
            "UPDATE contacts SET visibility_stamp=? * MAX(ABS(visibility_stamp)+1, ?) WHERE id=?",
            arrayOf(if (hidden) 1 else -1, System.currentTimeMillis(), contactId),
        )
        notifyMessagesChanged()
    }

    fun exchangeVisibility(context: Context, changes: JSONObject): JSONObject {
        val database = db(context)
        val result = JSONObject()
        var changed = false
        database.beginTransaction()
        try {
            database.rawQuery(
                """SELECT c.id, c.visibility_stamp, i.channel, i.external_key, i.conversation_key
                   FROM contacts c JOIN identities i ON i.contact_id=c.id""", null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    val stamp = cursor.getLong(1)
                    val keys = listOf(3, 4).mapNotNull { cursor.getString(it)?.trim() }
                        .filter { it.isNotEmpty() }.map { "${cursor.getString(2)}:$it".lowercase() }
                    for (key in keys) {
                        val remote = changes.optLong(key)
                        if (remote != Long.MIN_VALUE && kotlin.math.abs(remote) > kotlin.math.abs(stamp)) {
                            database.execSQL(
                                "UPDATE contacts SET visibility_stamp=? WHERE id=? AND ABS(visibility_stamp) < ?",
                                arrayOf(remote, id, kotlin.math.abs(remote)),
                            )
                            changed = true
                        }
                        if (stamp != 0L) result.put(key, stamp)
                    }
                }
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
        if (changed) notifyMessagesChanged()
        return result
    }

    fun setContactArchived(context: Context, contactId: Long, archived: Boolean) {
        val database = db(context)
        val cv = ContentValues().apply {
            put("is_archived", if (archived) 1 else 0)
            if (archived) put("is_pinned", 0)
        }
        database.update("contacts", cv, "id=?", arrayOf(contactId.toString()))
        notifyMessagesChanged()
    }

    /**
     * Splits a linked identity out of a multi-identity contact back into its own standalone contact,
     * moving messages belonging to `(channel, conversation_key)` with it.
     */
    fun unmergeIdentity(context: Context, identityId: Long): Long? {
        val database = db(context)
        var newContactId: Long? = null
        database.beginTransaction()
        try {
            val row = database.rawQuery(
                "SELECT contact_id, channel, conversation_key, raw_title FROM identities WHERE id=? LIMIT 1",
                arrayOf(identityId.toString()),
            ).use { c ->
                if (c.moveToFirst()) {
                    listOf(
                        c.getLong(0).toString(),
                        c.getString(1).orEmpty(),
                        c.getString(2).orEmpty(),
                        c.getString(3).orEmpty(),
                    )
                } else {
                    null
                }
            } ?: return null

            val oldContactId = row[0].toLong()
            val channelCode = row[1]
            val convKey = row[2]
            val rawTitle = sanitizeDisplayName(row[3]).ifBlank { convKey }

            val idCount = database.rawQuery(
                "SELECT COUNT(*) FROM identities WHERE contact_id=?",
                arrayOf(oldContactId.toString()),
            ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
            if (idCount <= 1) return null

            val cv = ContentValues().apply { put("display_name", rawTitle) }
            val createdId = database.insert("contacts", null, cv)
            if (createdId <= 0L) return null

            database.execSQL(
                "UPDATE identities SET contact_id=? WHERE id=?",
                arrayOf(createdId.toString(), identityId.toString()),
            )
            database.execSQL(
                "UPDATE messages SET contact_id=? WHERE contact_id=? AND channel=? AND conversation_key=?",
                arrayOf(createdId.toString(), oldContactId.toString(), channelCode, convKey),
            )
            database.execSQL(
                "UPDATE reactions SET contact_id=? WHERE target_message_id IN (SELECT id FROM messages WHERE contact_id=?)",
                arrayOf(createdId, createdId),
            )
            database.setTransactionSuccessful()
            newContactId = createdId
        } finally {
            database.endTransaction()
        }
        if (newContactId != null) notifyMessagesChanged()
        return newContactId
    }

    /** Full-text case-insensitive search across all stored message bodies, newest first. */
    fun searchMessages(
        context: Context,
        query: String,
        limit: Int = 30,
        signal: android.os.CancellationSignal? = null,
        channel: RelayChannel? = null,
    ): List<RelaySearchHit> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        val database = db(context)
        val escaped = q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        val pattern = "%$escaped%"
        val out = mutableListOf<RelaySearchHit>()
        val mCols = MESSAGE_COLUMNS.split(",").joinToString(", ") { "m.${it.trim()}" }
        database.rawQuery(
            "SELECT $mCols, c.display_name " +
                "FROM messages m INNER JOIN contacts c ON c.id = m.contact_id " +
                "WHERE (? = '' OR m.channel = ?) AND " +
                "(m.body LIKE ? ESCAPE '\\' OR (m.is_outgoing = 0 AND m.sender LIKE ? ESCAPE '\\')) " +
                "ORDER BY m.timestamp DESC LIMIT ?",
            arrayOf(channel?.code.orEmpty(), channel?.code.orEmpty(), pattern, pattern, limit.coerceIn(1, 100).toString()),
            signal,
        ).use { c ->
            while (c.moveToNext()) {
                val msg = readMessageRow(c)
                val cName = c.getString(c.getColumnIndexOrThrow("display_name")).orEmpty()
                out.add(RelaySearchHit(contactId = msg.contactId, contactName = cName, message = msg))
            }
        }
        return out
    }

    /**
     * Applies an authoritative message edit synced from the backup gateway (Signal `editMessage`,
     * Telegram `MessageEdited`, or WhatsApp `MESSAGE_EDIT`), preserving the previous version(s)
     * in `edit_history`.
     */
    fun applyRemoteEdit(
        context: Context,
        channel: RelayChannel,
        chatJid: String,
        chatPhone: String = "",
        chatName: String = "",
        fromMe: Boolean,
        newBody: String,
        editTimestampMs: Long,
        targetTimestampMs: Long,
        targetGatewayId: String = "",
        editEventId: String = "",
    ): Boolean {
        val cleanBody = newBody.trim()
        if (cleanBody.isEmpty() || targetTimestampMs <= 0L) return false
        if (channel == RelayChannel.SIGNAL && targetGatewayId.isBlank()) {
            // Linked-device edits can report fromMe=false. Keep the original author.
            val pattern = RelayEdits.signalTargetGlob(editEventId, targetTimestampMs) ?: return false
            val target = db(context).rawQuery(
                "SELECT $MESSAGE_COLUMNS FROM messages WHERE channel=? AND gateway_id GLOB ? LIMIT 2",
                arrayOf(channel.code, pattern),
            ).use { if (it.count == 1 && it.moveToFirst()) readMessageRow(it) else null } ?: return false
            return applyConfirmedEdit(context, target, cleanBody, editTimestampMs, target.gatewayId.orEmpty())
        }
        if (targetGatewayId.isNotBlank()) {
            val alias = if (channel == RelayChannel.TELEGRAM && fromMe) {
                val mid = targetGatewayId.substringAfterLast(':')
                if (targetGatewayId.startsWith("tg:out:")) "$chatJid:$mid" else "tg:out:$mid"
            } else targetGatewayId
            val target = db(context).rawQuery(
                "SELECT $MESSAGE_COLUMNS FROM messages WHERE channel=? AND gateway_id IN (?,?) AND is_outgoing=?",
                arrayOf(channel.code, targetGatewayId, alias, if (fromMe) "1" else "0"),
            ).use { if (it.moveToFirst()) readMessageRow(it) else null } ?: return false
            return applyConfirmedEdit(context, target, cleanBody, editTimestampMs, target.gatewayId.orEmpty())
        }
        val database = db(context)
        val cleanJid = chatJid.trim()
        val cleanName = sanitizeDisplayName(chatName)
        val digits = normalizePhoneDigits(chatPhone).ifBlank {
            if (cleanJid.endsWith("@lid", ignoreCase = true) || cleanJid.startsWith("tg:", ignoreCase = true) || cleanJid.startsWith("group:", ignoreCase = true)) {
                ""
            } else {
                normalizePhoneDigits(cleanJid)
            }
        }
        val tgId = if (channel == RelayChannel.TELEGRAM) extractTelegramChatId(cleanJid) else null

        val candidateContactIds = LinkedHashSet<Long>()
        database.rawQuery(
            "SELECT contact_id, conversation_key, raw_title, phone_or_handle, external_key FROM identities WHERE channel=?",
            arrayOf(channel.code),
        ).use { c ->
            while (c.moveToNext()) {
                val cid = c.getLong(0)
                val ck = c.getString(1).orEmpty()
                val rt = sanitizeDisplayName(c.getString(2).orEmpty())
                val ph = c.getString(3).orEmpty()
                val ek = c.getString(4).orEmpty()
                val matches = (ek.isNotBlank() && ek.equals(cleanJid, ignoreCase = true)) ||
                    ck.equals(cleanJid, ignoreCase = true) ||
                    (tgId != null && (extractTelegramChatId(ek) == tgId || extractTelegramChatId(ck) == tgId)) ||
                    (digits.length >= RELAY_MIN_MATCH_DIGITS && (phoneDigitsMatch(digits, normalizePhoneDigits(ph)) || phoneDigitsMatch(digits, normalizePhoneDigits(ek)))) ||
                    (cleanName.isNotBlank() && rt.equals(cleanName, ignoreCase = true))
                if (matches) candidateContactIds.add(cid)
            }
        }
        if (cleanName.isNotBlank()) {
            database.rawQuery(
                "SELECT id FROM contacts WHERE LOWER(display_name)=LOWER(?)",
                arrayOf(cleanName),
            ).use { c ->
                while (c.moveToNext()) candidateContactIds.add(c.getLong(0))
            }
        }
        if (candidateContactIds.isEmpty()) return false

        val outFlag = if (fromMe) "1" else "0"
        val lo = (targetTimestampMs - 5_000L).coerceAtLeast(0L)
        val hi = targetTimestampMs + 5_000L
        for (cid in candidateContactIds) {
            val row = database.rawQuery(
                "SELECT id, body, timestamp, edit_history, edited_at FROM messages " +
                    "WHERE contact_id=? AND channel=? AND is_outgoing=? AND timestamp BETWEEN ? AND ? " +
                    "ORDER BY ABS(timestamp - ?) ASC LIMIT 1",
                arrayOf(cid.toString(), channel.code, outFlag, lo.toString(), hi.toString(), targetTimestampMs.toString()),
            ).use { c ->
                if (c.moveToFirst()) {
                    Triple(
                        c.getLong(0) to c.getString(1).orEmpty(),
                        c.getLong(2),
                        (if (c.isNull(3)) null else c.getString(3)) to (if (c.isNull(4)) null else c.getLong(4)),
                    )
                } else {
                    null
                }
            } ?: continue

            val (idAndBody, origTs, histAndEditedAt) = row
            val (msgId, existingBody) = idAndBody
            if (existingBody.trim() == cleanBody || (histAndEditedAt.second ?: 0L) > editTimestampMs) return false

            val updatedHistory = RelayEdits.appendVersion(
                existing = RelayEdits.parseHistory(histAndEditedAt.first),
                oldBody = existingBody,
                oldTimestamp = histAndEditedAt.second ?: origTs,
            )
            val cv = ContentValues().apply {
                put("body", cleanBody)
                put("edit_history", RelayEdits.serializeHistory(updatedHistory))
                put("edited_at", if (editTimestampMs > 0L) editTimestampMs else System.currentTimeMillis())
            }
            database.update("messages", cv, "id=?", arrayOf(msgId.toString()))
            return true
        }
        return false
    }

    fun applyConfirmedEdit(context: Context, target: RelayMessage, text: String, ts: Long, gatewayId: String): Boolean {
        if (target.body == text || (target.editedAt ?: 0L) > ts) return false
        val history = RelayEdits.appendVersion(target.editHistory, target.body, target.editedAt ?: target.timestamp)
        val values = ContentValues().apply {
            put("body", text)
            put("edited_at", ts)
            put("edit_history", RelayEdits.serializeHistory(history))
            if (gatewayId.isNotBlank()) put("gateway_id", gatewayId)
        }
        val changed = db(context).updateWithOnConflict("messages", values, "id=? AND body=?",
            arrayOf(target.id.toString(), target.body), SQLiteDatabase.CONFLICT_IGNORE) > 0
        if (changed) notifyMessagesChanged()
        return changed
    }

    /** Returns local media file paths referenced by active view-once rows or recent messages so cache pruning keeps them. */
    fun getProtectedMediaPaths(context: Context): Set<String> {
        val database = db(context)
        val out = HashSet<String>()
        database.rawQuery(
            "SELECT media_path FROM messages WHERE media_path IS NOT NULL AND media_path != '' " +
                "AND (ephemeral='view_once' OR id IN (SELECT id FROM messages WHERE media_path IS NOT NULL ORDER BY timestamp DESC LIMIT 100))",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                c.getString(0)?.takeIf { it.isNotBlank() }?.let { out.add(it) }
            }
        }
        return out
    }

    fun mergeContacts(context: Context, sourceContactId: Long, targetContactId: Long): Boolean {
        if (sourceContactId == targetContactId) return false
        val database = db(context)
        database.beginTransaction()
        try {
            val ids = arrayOf(sourceContactId.toString(), targetContactId.toString())
            // The picker may have been open while a sync or deletion changed the roster.
            val bothExist = database.rawQuery("SELECT COUNT(*) FROM contacts WHERE id IN (?, ?)", ids)
                .use { it.moveToFirst() && it.getInt(0) == 2 }
            if (!bothExist) return false
            database.execSQL(
                """UPDATE contacts SET
                    avatar_path=COALESCE(NULLIF(avatar_path,''),(SELECT avatar_path FROM contacts WHERE id=?)),
                    is_pinned=MAX(is_pinned,(SELECT is_pinned FROM contacts WHERE id=?)),
                    is_archived=MIN(is_archived,(SELECT is_archived FROM contacts WHERE id=?))
                    WHERE id=?""",
                arrayOf(sourceContactId, sourceContactId, sourceContactId, targetContactId),
            )
            for (table in listOf("identities", "messages", "reactions")) {
                database.execSQL("UPDATE $table SET contact_id=? WHERE contact_id=?",
                    arrayOf(targetContactId, sourceContactId))
            }
            database.execSQL("DELETE FROM contacts WHERE id=?", arrayOf(sourceContactId))
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
        notifyMessagesChanged()
        return true
    }

    /** Preview the most recent message on the selected network, even in a merged thread. */
    fun channelPreviews(context: Context, channel: RelayChannel): Map<Long, RelayMessage> {
        val database = db(context)
        return buildMap {
            database.rawQuery(
                """SELECT $MESSAGE_COLUMNS FROM messages WHERE id IN (
                    SELECT (SELECT id FROM messages WHERE contact_id=c.id AND channel=?
                            ORDER BY timestamp DESC, id DESC LIMIT 1) FROM contacts c
                )""", arrayOf(channel.code),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val message = readMessageRow(cursor)
                    put(message.contactId, message)
                }
            }
        }
    }

    private fun readMessageRow(c: Cursor): RelayMessage = RelayMessage(
        id = c.getLong(0),
        contactId = c.getLong(1),
        channel = RelayChannel.fromCode(c.getString(2)),
        conversationKey = c.getString(3),
        sender = c.getString(4),
        body = c.getString(5),
        timestamp = c.getLong(6),
        isOutgoing = c.getInt(7) == 1,
        isReadLocally = c.getInt(8) == 1,
        isReadReceiptSent = c.getInt(9) == 1,
        kind = RelayAttachments.Kind.fromDb(c.getString(10)),
        ephemeral = RelayAttachments.Ephemeral.fromDb(c.getString(11)),
        state = RelayAttachments.State.fromDb(c.getString(12)),
        mediaSha256 = if (c.isNull(13)) null else c.getString(13),
        mediaPath = if (c.isNull(14)) null else c.getString(14),
        mediaMsgId = if (c.isNull(15)) null else c.getString(15),
        replyToSender = if (c.isNull(16)) null else c.getString(16),
        replyToText = if (c.isNull(17)) null else c.getString(17),
        editHistory = if (c.isNull(18)) emptyList() else RelayEdits.parseHistory(c.getString(18)),
        editedAt = if (c.isNull(19)) null else c.getLong(19),
        gatewayId = c.getString(20),
        notificationTimestamp = if (c.isNull(21)) null else c.getLong(21),
        clientId = c.getString(22),
    )

    /** Returns the most recent 200 messages for [contactId] in ascending chronological order. */
    fun getMessagesForContact(context: Context, contactId: Long): List<RelayMessage> {
        val database = db(context)
        val out = mutableListOf<RelayMessage>()
        database.rawQuery(
            "SELECT $MESSAGE_COLUMNS FROM (" +
                "SELECT $MESSAGE_COLUMNS FROM messages WHERE contact_id=? ORDER BY timestamp DESC, id DESC LIMIT 200" +
                ") ORDER BY timestamp ASC, id ASC",
            arrayOf(contactId.toString()),
        ).use { c ->
            while (c.moveToNext()) out.add(readMessageRow(c))
        }
        return telegramThread(out) { it.gatewayId }
    }

    fun getIdentitiesForContact(context: Context, contactId: Long): List<RelayIdentity> {
        val database = db(context)
        val out = mutableListOf<RelayIdentity>()
        database.rawQuery(
            "SELECT id, contact_id, channel, conversation_key, raw_title, phone_or_handle, external_key " +
                "FROM identities WHERE contact_id=?",
            arrayOf(contactId.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    RelayIdentity(
                        id = c.getLong(0),
                        contactId = c.getLong(1),
                        channel = RelayChannel.fromCode(c.getString(2)),
                        conversationKey = c.getString(3).orEmpty(),
                        rawTitle = c.getString(4).orEmpty(),
                        phoneOrHandle = c.getString(5).orEmpty(),
                        externalKey = c.getString(6).orEmpty(),
                    )
                )
            }
        }
        return out
    }

    fun getMessageById(context: Context, msgId: Long): RelayMessage? {
        val database = db(context)
        return database.rawQuery(
            "SELECT $MESSAGE_COLUMNS FROM messages WHERE id=? LIMIT 1",
            arrayOf(msgId.toString()),
        ).use { if (it.moveToFirst()) readMessageRow(it) else null }
    }

    fun updateMediaState(
        context: Context,
        msgId: Long,
        state: RelayAttachments.State,
        sha256: String?,
        path: String?,
        mediaMsgId: String? = null,
        kind: RelayAttachments.Kind? = null,
    ) {
        val database = db(context)
        val cv = ContentValues().apply {
            put("state", state.dbValue)
            put("media_sha256", sha256)
            put("media_path", path)
            if (mediaMsgId != null) put("media_msg_id", mediaMsgId)
            if (kind != null) put("kind", kind.dbValue)
        }
        // A later sync (or another concurrent sync) must not reuse a Telegram
        // attachment after the original row drops out of the candidate list.
        val changed = if (mediaMsgId?.startsWith("tg_") == true) {
            database.update(
                "messages", cv,
                "id=? AND NOT EXISTS (SELECT 1 FROM messages WHERE media_msg_id=? AND id<>?)",
                arrayOf(msgId.toString(), mediaMsgId, msgId.toString()),
            )
        } else database.update("messages", cv, "id=? AND state!='purged'", arrayOf(msgId.toString()))
        if (changed == 0) return
        notifyMessagesChanged()
    }

    fun markPurged(context: Context, msgId: Long) {
        updateMediaState(
            context = context,
            msgId = msgId,
            state = RelayAttachments.State.PURGED,
            sha256 = null,
            path = null,
        )
    }

    fun placeholderMessages(context: Context, contactId: Long? = null): List<RelayMessage> {
        val database = db(context)
        val out = mutableListOf<RelayMessage>()
        val cursor = if (contactId != null) {
            database.rawQuery(
                "SELECT $MESSAGE_COLUMNS FROM messages WHERE contact_id=? AND state='placeholder' " +
                    "ORDER BY timestamp DESC, id DESC LIMIT 200",
                arrayOf(contactId.toString()),
            )
        } else {
            database.rawQuery(
                "SELECT $MESSAGE_COLUMNS FROM messages WHERE state='placeholder' " +
                    "ORDER BY timestamp DESC, id DESC LIMIT 200",
                null,
            )
        }
        cursor.use { c ->
            while (c.moveToNext()) out.add(readMessageRow(c))
        }
        return out
    }

    // Include already downloaded and purged rows. Neither is in the candidate
    // list, but their private previews must never match another message by time.
    fun viewOnceArchiveIds(context: Context, sinceMs: Long): Set<String> = buildSet {
        db(context).rawQuery(
            """SELECT gateway_id, media_msg_id FROM messages
               WHERE ephemeral='view_once' AND timestamp>=?""",
            arrayOf(sinceMs.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                for (i in 0..1) cursor.getString(i)?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
        }
    }

    /**
     * Returns recent WA/TG messages without a local media file (`state != 'purged'`) so
     * server-archived photos (including captioned Telegram photos whose notification lacked `🖼`)
     * can be attached cleanly.
     */
    fun recentMediaCandidateMessages(
        context: Context,
        contactId: Long?,
        sinceMs: Long,
        limit: Int = 80,
    ): List<RelayMessage> {
        val database = db(context)
        val out = mutableListOf<RelayMessage>()
        val cursor = if (contactId != null) {
            database.rawQuery(
                "SELECT $MESSAGE_COLUMNS FROM messages " +
                    "WHERE contact_id=? AND channel IN ('WA','TG','SG') " +
                    "AND (media_path IS NULL OR media_path='') AND state != 'purged' " +
                    "AND timestamp >= ? ORDER BY timestamp DESC LIMIT ?",
                arrayOf(contactId.toString(), sinceMs.toString(), limit.toString()),
            )
        } else {
            database.rawQuery(
                "SELECT $MESSAGE_COLUMNS FROM messages " +
                    "WHERE channel IN ('WA','TG','SG') " +
                    "AND (media_path IS NULL OR media_path='') AND state != 'purged' " +
                    "AND timestamp >= ? ORDER BY timestamp DESC LIMIT ?",
                arrayOf(sinceMs.toString(), limit.toString()),
            )
        }
        cursor.use { c ->
            while (c.moveToNext()) out.add(readMessageRow(c))
        }
        return out
    }

    fun latestPlaceholderTimestampMs(context: Context): Long? {
        val database = db(context)
        return database.rawQuery(
            "SELECT MAX(timestamp) FROM messages WHERE state='placeholder'",
            null,
        ).use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
    }

    private fun findOrCreateContactForIdentity(
        database: SQLiteDatabase,
        channel: RelayChannel,
        conversationKey: String,
        rawTitle: String,
        phoneOrHandle: String,
        externalKey: String,
    ): Long {
        val normTitle = sanitizeDisplayName(rawTitle)
        val cleanPhone = phoneOrHandle.trim()
        val cleanExt = externalKey.trim()

        // 1. Exact identity match by (channel, conversation_key)
        data class ExistingIdRow(val id: Long, val contactId: Long, val phone: String, val extKey: String)
        val existingByConv = database.rawQuery(
            "SELECT id, contact_id, phone_or_handle, external_key FROM identities WHERE channel=? AND conversation_key=? LIMIT 1",
            arrayOf(channel.code, conversationKey),
        ).use { c ->
            if (c.moveToFirst()) {
                ExistingIdRow(c.getLong(0), c.getLong(1), c.getString(2).orEmpty(), c.getString(3).orEmpty())
            } else {
                null
            }
        }
        if (existingByConv != null) {
            val updateCv = ContentValues()
            if ((existingByConv.phone.isBlank() && cleanPhone.isNotBlank()) ||
                (channel == RelayChannel.SMS && cleanPhone.startsWith("+") && existingByConv.phone == cleanPhone.drop(1))
            ) updateCv.put("phone_or_handle", cleanPhone)
            if (existingByConv.extKey.isBlank() && cleanExt.isNotBlank()) updateCv.put("external_key", cleanExt)
            if (updateCv.size() > 0) {
                database.update("identities", updateCv, "id=?", arrayOf(existingByConv.id.toString()))
            }
            return existingByConv.contactId
        }

        // 2. Exact match by (channel, external_key) when available (e.g., WhatsApp @lid or Telegram ndid_)
        if (cleanExt.isNotBlank()) {
            val existingByExt = database.rawQuery(
                "SELECT id, contact_id, phone_or_handle FROM identities WHERE channel=? AND LOWER(external_key)=LOWER(?) LIMIT 1",
                arrayOf(channel.code, cleanExt),
            ).use { c ->
                if (c.moveToFirst()) Triple(c.getLong(0), c.getLong(1), c.getString(2).orEmpty()) else null
            }
            if (existingByExt != null) {
                val (idRowId, cid, prevPhone) = existingByExt
                val updateCv = ContentValues().apply {
                    put("conversation_key", conversationKey)
                    if (normTitle.isNotBlank()) put("raw_title", normTitle)
                    if (prevPhone.isBlank() && cleanPhone.isNotBlank()) put("phone_or_handle", cleanPhone)
                }
                database.update("identities", updateCv, "id=?", arrayOf(idRowId.toString()))
                return cid
            }
        }

        // 3. Match existing contact by phone digits (trailing 8) or normalized display name
        val queryDigits = normalizePhoneDigits(cleanPhone)
        var contactId: Long? = null
        if (queryDigits.length >= RELAY_MIN_MATCH_DIGITS) {
            database.rawQuery("SELECT contact_id, phone_or_handle FROM identities WHERE phone_or_handle != ''", null).use { c ->
                while (c.moveToNext()) {
                    if (phoneDigitsMatch(queryDigits, normalizePhoneDigits(c.getString(1).orEmpty()))) {
                        contactId = c.getLong(0)
                        break
                    }
                }
            }
        }
        if (contactId == null && normTitle.isNotBlank()) {
            contactId = database.rawQuery(
                "SELECT id FROM contacts WHERE LOWER(display_name)=LOWER(?) LIMIT 1",
                arrayOf(normTitle),
            ).use { if (it.moveToFirst()) it.getLong(0) else null }
        }
        val resolvedContactId = contactId ?: run {
            val cv = ContentValues().apply { put("display_name", normTitle.ifBlank { conversationKey }) }
            database.insert("contacts", null, cv)
        }

        val idCv = ContentValues().apply {
            put("contact_id", resolvedContactId)
            put("channel", channel.code)
            put("conversation_key", conversationKey)
            put("raw_title", normTitle)
            put("phone_or_handle", cleanPhone)
            put("external_key", cleanExt)
        }
        database.insert("identities", null, idCv)
        return resolvedContactId
    }

    fun refreshContacts() {
        val helper = dbHelper ?: return
        val database = helper.readableDatabase
        data class ContactDbRow(val id: Long, val name: String, val avatarPath: String?, val isPinned: Boolean, val isArchived: Boolean, val isHidden: Boolean)
        val contactRows = mutableListOf<ContactDbRow>()
        database.rawQuery("SELECT id, display_name, avatar_path, is_pinned, is_archived, visibility_stamp FROM contacts", null).use { c ->
            while (c.moveToNext()) {
                val av = if (c.isNull(2)) null else c.getString(2).takeIf { it.isNotBlank() }
                contactRows.add(
                    ContactDbRow(
                        id = c.getLong(0),
                        name = c.getString(1),
                        avatarPath = av,
                        isPinned = c.getInt(3) == 1,
                        isArchived = c.getInt(4) == 1,
                        isHidden = c.getLong(5) > 0,
                    )
                )
            }
        }

        val identitiesByContact = mutableMapOf<Long, MutableList<RelayIdentity>>()
        database.rawQuery(
            "SELECT id, contact_id, channel, conversation_key, raw_title, phone_or_handle, external_key FROM identities",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val idObj = RelayIdentity(
                    id = c.getLong(0),
                    contactId = c.getLong(1),
                    channel = RelayChannel.fromCode(c.getString(2)),
                    conversationKey = c.getString(3),
                    rawTitle = c.getString(4),
                    phoneOrHandle = c.getString(5).orEmpty(),
                    externalKey = c.getString(6).orEmpty(),
                )
                identitiesByContact.getOrPut(idObj.contactId) { mutableListOf() }.add(idObj)
            }
        }

        val result = contactRows.map { row ->
            val cid = row.id
            val lastMsg = database.rawQuery(
                "SELECT $MESSAGE_COLUMNS FROM messages WHERE contact_id=? ORDER BY timestamp DESC, id DESC LIMIT 1",
                arrayOf(cid.toString()),
            ).use { if (it.moveToFirst()) readMessageRow(it) else null }

            var unreadLocal = 0
            var unackRemote = 0
            database.rawQuery(
                "SELECT SUM(CASE WHEN is_outgoing=0 AND is_read_locally=0 THEN 1 ELSE 0 END), " +
                    "SUM(CASE WHEN is_outgoing=0 AND is_read_receipt_sent=0 THEN 1 ELSE 0 END) " +
                    "FROM messages WHERE contact_id=?",
                arrayOf(cid.toString()),
            ).use { c ->
                if (c.moveToFirst()) {
                    unreadLocal = c.getInt(0)
                    unackRemote = c.getInt(1)
                }
            }
            RelayContact(
                id = cid,
                displayName = row.name,
                identities = identitiesByContact[cid].orEmpty(),
                lastMessage = lastMsg,
                unreadLocalCount = unreadLocal,
                hasUnacknowledgedRemote = unackRemote > 0,
                avatarPath = row.avatarPath,
                isPinned = row.isPinned,
                isArchived = row.isArchived,
                isHidden = row.isHidden,
            )
        }.sortedWith(
            compareBy<RelayContact> { it.isHidden }.thenByDescending { it.isPinned }
                .thenByDescending { it.lastMessage?.timestamp ?: 0L },
        )

        _contacts.value = result
    }

    private class RelayDbHelper(
        context: Context,
    ) : SQLiteOpenHelper(context, "relay_inbox.db", null, DB_VERSION) {
        override fun onOpen(db: SQLiteDatabase) {
            super.onOpen(db)
            db.execSQL("CREATE TABLE IF NOT EXISTS relay_pending_reads(message_id INTEGER PRIMARY KEY)")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS queue_relay_read AFTER UPDATE OF is_read_locally ON messages
                WHEN OLD.is_read_locally=0 AND NEW.is_read_locally=1 AND NEW.is_outgoing=0
                BEGIN INSERT OR IGNORE INTO relay_pending_reads VALUES(NEW.id); END""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS forget_relay_read AFTER DELETE ON messages
                BEGIN DELETE FROM relay_pending_reads WHERE message_id=OLD.id; END""")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE contacts (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    display_name TEXT NOT NULL,
                    avatar_path TEXT DEFAULT '',
                    is_pinned INTEGER NOT NULL DEFAULT 0,
                    visibility_stamp INTEGER NOT NULL DEFAULT 0,
                    is_archived INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE identities (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    contact_id INTEGER NOT NULL,
                    channel TEXT NOT NULL,
                    conversation_key TEXT NOT NULL,
                    raw_title TEXT NOT NULL,
                    phone_or_handle TEXT DEFAULT '',
                    external_key TEXT DEFAULT ''
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE messages (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    contact_id INTEGER NOT NULL,
                    channel TEXT NOT NULL,
                    conversation_key TEXT NOT NULL,
                    sender TEXT NOT NULL,
                    body TEXT NOT NULL,
                    timestamp INTEGER NOT NULL,
                    is_outgoing INTEGER NOT NULL DEFAULT 0,
                    is_read_locally INTEGER NOT NULL DEFAULT 0,
                    is_read_receipt_sent INTEGER NOT NULL DEFAULT 0,
                    kind TEXT NOT NULL DEFAULT 'text',
                    ephemeral TEXT NOT NULL DEFAULT 'none',
                    state TEXT NOT NULL DEFAULT 'final',
                    media_sha256 TEXT,
                    media_path TEXT,
                    media_msg_id TEXT,
                    reply_to_sender TEXT,
                    reply_to_text TEXT,
                    edit_history TEXT,
                    edited_at INTEGER
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX idx_msg_contact_ts ON messages(contact_id, timestamp)")
            db.execSQL("CREATE INDEX idx_msg_state ON messages(contact_id, state)")
            db.execSQL("CREATE INDEX idx_id_chan_key ON identities(channel, conversation_key)")
            db.execSQL("CREATE INDEX idx_id_ext_key ON identities(channel, external_key)")
            db.execSQL(
                """
                CREATE TABLE reactions (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    contact_id INTEGER NOT NULL,
                    channel TEXT NOT NULL,
                    target_message_id INTEGER NOT NULL,
                    sender TEXT NOT NULL,
                    emoji TEXT NOT NULL,
                    is_outgoing INTEGER NOT NULL DEFAULT 0,
                    timestamp INTEGER NOT NULL,
                    UNIQUE(target_message_id, sender, emoji)
                )
                """.trimIndent(),
            )
            addGatewayId(db)
            db.execSQL("ALTER TABLE messages ADD COLUMN notification_timestamp INTEGER")
            db.execSQL("CREATE INDEX idx_reactions_contact ON reactions(contact_id, target_message_id)")
        }

        private fun existingColumns(db: SQLiteDatabase, table: String): Set<String> {
            val cols = mutableSetOf<String>()
            db.rawQuery("PRAGMA table_info($table)", null).use { c ->
                val nameIdx = c.getColumnIndex("name")
                while (c.moveToNext()) {
                    if (nameIdx >= 0) cols.add(c.getString(nameIdx))
                }
            }
            return cols
        }

        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            android.util.Log.w("RelayStore", "Allowing DB downgrade from v$oldVersion to v$newVersion without crashing")
        }

        private fun addGatewayId(db: SQLiteDatabase) {
            if ("gateway_id" !in existingColumns(db, "messages")) {
                db.execSQL("ALTER TABLE messages ADD COLUMN gateway_id TEXT")
            }
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_msg_gateway ON messages(channel, gateway_id)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                val msgCols = existingColumns(db, "messages")
                val v2Columns = listOf(
                    "kind" to "TEXT NOT NULL DEFAULT 'text'",
                    "ephemeral" to "TEXT NOT NULL DEFAULT 'none'",
                    "state" to "TEXT NOT NULL DEFAULT 'final'",
                    "media_sha256" to "TEXT",
                    "media_path" to "TEXT",
                )
                for ((colName, colDef) in v2Columns) {
                    if (colName !in msgCols) {
                        db.execSQL("ALTER TABLE messages ADD COLUMN $colName $colDef")
                    }
                }
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_msg_state ON messages(contact_id, state)")
            }
            if (oldVersion < 3) {
                val contactCols = existingColumns(db, "contacts")
                if ("avatar_path" !in contactCols) {
                    db.execSQL("ALTER TABLE contacts ADD COLUMN avatar_path TEXT DEFAULT ''")
                }
                val idCols = existingColumns(db, "identities")
                if ("external_key" !in idCols) {
                    db.execSQL("ALTER TABLE identities ADD COLUMN external_key TEXT DEFAULT ''")
                }
                val msgCols = existingColumns(db, "messages")
                if ("media_msg_id" !in msgCols) {
                    db.execSQL("ALTER TABLE messages ADD COLUMN media_msg_id TEXT")
                }
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_id_ext_key ON identities(channel, external_key)")
            }
            if (oldVersion < 4) {
                val msgCols = existingColumns(db, "messages")
                if ("reply_to_sender" !in msgCols) {
                    db.execSQL("ALTER TABLE messages ADD COLUMN reply_to_sender TEXT")
                }
                if ("reply_to_text" !in msgCols) {
                    db.execSQL("ALTER TABLE messages ADD COLUMN reply_to_text TEXT")
                }
                // Backfill: any incoming message older than or equal to an outgoing message in the same
                // (contact, channel) was clearly already read.
                db.execSQL(
                    "UPDATE messages SET is_read_locally=1, is_read_receipt_sent=1 " +
                        "WHERE is_outgoing=0 AND timestamp <= (" +
                        "SELECT MAX(m2.timestamp) FROM messages m2 " +
                        "WHERE m2.contact_id=messages.contact_id AND m2.channel=messages.channel AND m2.is_outgoing=1" +
                        ")",
                )
            }
            if (oldVersion < 5) {
                val contactCols = existingColumns(db, "contacts")
                if ("is_pinned" !in contactCols) {
                    db.execSQL("ALTER TABLE contacts ADD COLUMN is_pinned INTEGER NOT NULL DEFAULT 0")
                }
                if ("is_archived" !in contactCols) {
                    db.execSQL("ALTER TABLE contacts ADD COLUMN is_archived INTEGER NOT NULL DEFAULT 0")
                }
                // Sanitize existing Unicode bidi/isolate markers & leading WhatsApp pushname tildes
                val contactFixes = mutableListOf<Pair<Long, String>>()
                db.rawQuery("SELECT id, display_name FROM contacts", null).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val raw = c.getString(1).orEmpty()
                        val cleaned = sanitizeDisplayName(raw)
                        if (cleaned.isNotBlank() && cleaned != raw) {
                            contactFixes.add(id to cleaned)
                        }
                    }
                }
                for ((id, cleaned) in contactFixes) {
                    val cv = ContentValues().apply { put("display_name", cleaned) }
                    db.update("contacts", cv, "id=?", arrayOf(id.toString()))
                }
                val senderFixes = mutableListOf<Pair<String, String>>()
                db.rawQuery("SELECT DISTINCT sender FROM messages", null).use { c ->
                    while (c.moveToNext()) {
                        val raw = c.getString(0).orEmpty()
                        val cleaned = sanitizeDisplayName(raw)
                        if (cleaned.isNotBlank() && cleaned != raw) {
                            senderFixes.add(raw to cleaned)
                        }
                    }
                }
                for ((raw, cleaned) in senderFixes) {
                    val cv = ContentValues().apply { put("sender", cleaned) }
                    db.update("messages", cv, "sender=?", arrayOf(raw))
                }
            }
            if (oldVersion < 6) {
                val msgCols = existingColumns(db, "messages")
                if ("edit_history" !in msgCols) {
                    db.execSQL("ALTER TABLE messages ADD COLUMN edit_history TEXT")
                }
                if ("edited_at" !in msgCols) {
                    db.execSQL("ALTER TABLE messages ADD COLUMN edited_at INTEGER")
                }
                // Backfill: fold already-ingested duplicate edited messages (e.g. Signal notification edits)
                // into a single message with expandable edit_history.
                data class MsgScanRow(
                    val id: Long,
                    val contactId: Long,
                    val channel: String,
                    val sender: String,
                    val isOutgoing: Int,
                    var body: String,
                    val ts: Long,
                    var history: List<RelayEditVersion>,
                    var editedAt: Long?,
                )
                val rows = mutableListOf<MsgScanRow>()
                db.rawQuery(
                    "SELECT id, contact_id, channel, sender, is_outgoing, body, timestamp, edit_history, edited_at " +
                        "FROM messages WHERE kind='text' ORDER BY contact_id ASC, timestamp ASC, id ASC",
                    null,
                ).use { c ->
                    while (c.moveToNext()) {
                        rows.add(
                            MsgScanRow(
                                id = c.getLong(0),
                                contactId = c.getLong(1),
                                channel = c.getString(2).orEmpty(),
                                sender = c.getString(3).orEmpty(),
                                isOutgoing = c.getInt(4),
                                body = c.getString(5).orEmpty(),
                                ts = c.getLong(6),
                                history = if (c.isNull(7)) emptyList() else RelayEdits.parseHistory(c.getString(7)),
                                editedAt = if (c.isNull(8)) null else c.getLong(8),
                            ),
                        )
                    }
                }
                val kept = mutableListOf<MsgScanRow>()
                val toDelete = mutableListOf<Long>()
                val modified = LinkedHashMap<Long, MsgScanRow>()
                for (cur in rows) {
                    val prev = kept.lastOrNull()
                    if (prev != null &&
                        prev.contactId == cur.contactId &&
                        prev.channel == cur.channel &&
                        prev.isOutgoing == cur.isOutgoing &&
                        prev.sender.equals(cur.sender, ignoreCase = true) &&
                        RelayEdits.isLikelyEditOf(prev.body, cur.body, cur.ts - prev.ts)
                    ) {
                        prev.history = RelayEdits.appendVersion(prev.history, prev.body, prev.editedAt ?: prev.ts)
                        prev.body = cur.body
                        prev.editedAt = cur.ts
                        modified[prev.id] = prev
                        toDelete.add(cur.id)
                    } else {
                        kept.add(cur)
                    }
                }
                for ((id, row) in modified) {
                    val cv = ContentValues().apply {
                        put("body", row.body)
                        put("edit_history", RelayEdits.serializeHistory(row.history))
                        if (row.editedAt != null) put("edited_at", row.editedAt)
                    }
                    db.update("messages", cv, "id=?", arrayOf(id.toString()))
                }
                for (delId in toDelete) {
                    db.execSQL("DELETE FROM messages WHERE id=?", arrayOf(delId.toString()))
                }
            }
            if (oldVersion < 9) {
                // Both the incoming-recovery and conversation builds shipped a v8 schema.
                addGatewayId(db)
                if ("visibility_stamp" !in existingColumns(db, "contacts")) {
                    db.execSQL("ALTER TABLE contacts ADD COLUMN visibility_stamp INTEGER NOT NULL DEFAULT 0")
                }
            }
            if (oldVersion < 7) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS reactions (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        contact_id INTEGER NOT NULL,
                        channel TEXT NOT NULL,
                        target_message_id INTEGER NOT NULL,
                        sender TEXT NOT NULL,
                        emoji TEXT NOT NULL,
                        is_outgoing INTEGER NOT NULL DEFAULT 0,
                        timestamp INTEGER NOT NULL,
                        UNIQUE(target_message_id, sender, emoji)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_reactions_contact ON reactions(contact_id, target_message_id)")
                // Purge legacy Signal reaction messages erroneously archived as literal "null"
                db.execSQL("DELETE FROM messages WHERE channel='SG' AND lower(trim(body)) IN ('null', 'none')")
            }
            if (oldVersion < 10) archiveWhatsAppStatus(db)
            if (oldVersion < 12 && "notification_timestamp" !in existingColumns(db, "messages")) {
                db.execSQL("ALTER TABLE messages ADD COLUMN notification_timestamp INTEGER")
            }
            if (oldVersion < 11) {
                db.execSQL(
                    """UPDATE messages SET kind='image', ephemeral='view_once', state='placeholder'
                       WHERE channel='WA' AND is_outgoing=0 AND body=? AND kind='text'
                       AND state='final' AND coalesce(media_path,'')=''""",
                    arrayOf(RelayAttachments.MISSED_VIEW_ONCE),
                )
            }
        }

        // SQLiteOpenHelper wraps the upgrade in a transaction. Preserve the original
        // rows and media paths, including IDs, outside all chat and sync queries.
        private fun archiveWhatsAppStatus(db: SQLiteDatabase) {
            fun move(table: String, condition: String) {
                val archive = "wa_status_$table"
                db.execSQL("CREATE TABLE $archive AS SELECT * FROM $table WHERE $condition")
                db.execSQL("DELETE FROM $table WHERE id IN (SELECT id FROM $archive)")
            }
            val status = "channel='WA' AND lower(trim(conversation_key))='$WA_STATUS_JID'"
            move("messages", status)
            move("reactions", "target_message_id IN (SELECT id FROM wa_status_messages)")
            move("identities", "channel='WA' AND (lower(trim(conversation_key))='$WA_STATUS_JID' " +
                "OR lower(trim(external_key))='$WA_STATUS_JID')")
            // A manually merged contact may still have real conversations.
            move("contacts", "id IN (SELECT contact_id FROM wa_status_identities) " +
                "AND NOT EXISTS (SELECT 1 FROM identities WHERE contact_id=contacts.id) " +
                "AND NOT EXISTS (SELECT 1 FROM messages WHERE contact_id=contacts.id)")
        }
    }

    fun getReactionsForContact(context: Context, contactId: Long): Map<Long, List<RelayReactionEntry>> {
        val database = db(context)
        val out = LinkedHashMap<Long, MutableList<RelayReactionEntry>>()
        runCatching {
            database.rawQuery(
                "SELECT target_message_id, sender, emoji, is_outgoing, timestamp " +
                    "FROM reactions WHERE contact_id=? ORDER BY timestamp ASC",
                arrayOf(contactId.toString()),
            ).use { c ->
                while (c.moveToNext()) {
                    val targetId = c.getLong(0)
                    val entry = RelayReactionEntry(
                        targetMessageId = targetId,
                        sender = c.getString(1).orEmpty(),
                        emoji = c.getString(2).orEmpty(),
                        isOutgoing = c.getInt(3) != 0,
                        timestamp = c.getLong(4),
                    )
                    out.getOrPut(targetId) { mutableListOf() }.add(entry)
                }
            }
        }
        return out
    }

    fun upsertReaction(
        context: Context,
        contactId: Long,
        channel: RelayChannel,
        targetMessageId: Long,
        sender: String,
        emoji: String,
        isOutgoing: Boolean,
        remove: Boolean = false,
        timestampMs: Long = System.currentTimeMillis(),
        notify: Boolean = true,
    ): Boolean {
        val cleanEmoji = emoji.trim()
        if (cleanEmoji.isEmpty() || contactId <= 0L || targetMessageId <= 0L) return false
        val cleanSender = sanitizeDisplayName(sender).ifBlank { if (isOutgoing) OUTGOING_SENDER else "Unknown" }
        val database = db(context)
        if (channel == RelayChannel.TELEGRAM && isOutgoing) {
            // Telegram's picker replaces our previous choice. Preserve other participants.
            val args = arrayOf(targetMessageId.toString())
            val where = "target_message_id=? AND is_outgoing=1"
            database.beginTransaction()
            try {
                val existing = database.rawQuery("SELECT emoji FROM reactions WHERE $where", args)
                    .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                if (existing == (if (remove) emptyList() else listOf(cleanEmoji))) return false
                database.delete("reactions", where, args)
                if (!remove) database.execSQL(
                    """INSERT INTO reactions(contact_id, channel, target_message_id, sender, emoji, is_outgoing, timestamp)
                       VALUES(?, 'TG', ?, ?, ?, 1, ?)""",
                    arrayOf<Any>(contactId, targetMessageId, cleanSender, cleanEmoji, timestampMs),
                )
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
            if (notify) notifyMessagesChanged()
            return true
        }
        val changed = if (remove) {
            database.delete(
                "reactions",
                "target_message_id=? AND lower(sender)=lower(?) AND emoji=?",
                arrayOf(targetMessageId.toString(), cleanSender, cleanEmoji),
            ) > 0
        } else {
            val cv = ContentValues().apply {
                put("contact_id", contactId)
                put("channel", channel.code)
                put("target_message_id", targetMessageId)
                put("sender", cleanSender)
                put("emoji", cleanEmoji)
                put("is_outgoing", if (isOutgoing) 1 else 0)
                put("timestamp", timestampMs)
            }
            database.insertWithOnConflict("reactions", null, cv, SQLiteDatabase.CONFLICT_REPLACE) > 0L
        }
        if (changed && notify) notifyMessagesChanged()
        return changed
    }

    fun applyRemoteReaction(
        context: Context,
        channel: RelayChannel,
        chatJid: String,
        chatName: String,
        sender: String,
        fromMe: Boolean,
        emoji: String,
        targetTimestampMs: Long,
        remove: Boolean,
        timestampMs: Long,
        targetRemoteId: String = "",
        targetBody: String = "",
        targetFromMe: Boolean? = null,
    ): Boolean {
        val cleanEmoji = emoji.trim()
        if (cleanEmoji.isEmpty() || targetTimestampMs <= 0L) return false
        val database = db(context)
        if (channel == RelayChannel.TELEGRAM) {
            val chat = chatJid.removePrefix("tg:")
            if (chat.toLongOrNull() == null || targetFromMe == null) return false
            val aliases = listOf("tg:$chat", "tg:${chat.removePrefix("100")}", chat, "ndid_$chat")
            val candidates = database.rawQuery(
                """SELECT DISTINCT m.id, m.contact_id, m.body, m.media_msg_id, m.timestamp
                   FROM messages m JOIN identities i ON i.contact_id=m.contact_id AND i.channel=m.channel
                        AND i.conversation_key=m.conversation_key
                   WHERE m.channel='TG' AND m.is_outgoing=? AND m.timestamp BETWEEN ? AND ?
                     AND (i.external_key IN (?,?,?,?) OR m.conversation_key IN (?,?,?,?))""",
                arrayOf(if (targetFromMe) "1" else "0", (targetTimestampMs - 15000).toString(),
                    (targetTimestampMs + 15000).toString(), *aliases.toTypedArray(), *aliases.toTypedArray()),
            ).use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val media = c.getString(3).orEmpty().replace('_', ':')
                        val exact = media.isNotBlank() && media == targetRemoteId
                        if (!exact && targetBody.isNotBlank() && c.getString(2).orEmpty().trim().take(120) != targetBody) continue
                        add(Triple(c.getLong(0), c.getLong(1), exact || c.getLong(4) / 1000 == targetTimestampMs / 1000))
                    }
                }
            }
            val match = candidates.filter { it.third }.singleOrNull() ?: candidates.singleOrNull() ?: return false
            return upsertReaction(context, match.second, channel, match.first, sender, cleanEmoji,
                fromMe, remove, timestampMs, notify = false)
        }
        // Find the target message within ±15s in this channel (preferring matching chatJid / contact)
        val lo = targetTimestampMs - 15_000L
        val hi = targetTimestampMs + 15_000L
        var targetMsgId = -1L
        var targetContactId = -1L
        var bestScore = -1
        val normChat = chatJid.trim().lowercase()
        val normName = sanitizeDisplayName(chatName).lowercase()
        database.rawQuery(
            """
            SELECT m.id, m.contact_id, m.conversation_key, m.timestamp, c.display_name
            FROM messages m
            JOIN contacts c ON c.id = m.contact_id
            WHERE m.channel = ? AND m.timestamp BETWEEN ? AND ?
            ORDER BY ABS(m.timestamp - ?) ASC
            LIMIT 20
            """.trimIndent(),
            arrayOf(channel.code, lo.toString(), hi.toString(), targetTimestampMs.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                val mid = c.getLong(0)
                val cid = c.getLong(1)
                val ckey = c.getString(2).orEmpty().trim().lowercase()
                val mts = c.getLong(3)
                val cname = sanitizeDisplayName(c.getString(4).orEmpty()).lowercase()
                var score = 0
                if (normChat.isNotEmpty() && (ckey == normChat || ckey.contains(normChat))) score += 10
                if (normName.isNotEmpty() && cname == normName) score += 8
                if (kotlin.math.abs(mts - targetTimestampMs) <= 2_000L) score += 4
                if (score > bestScore) {
                    bestScore = score
                    targetMsgId = mid
                    targetContactId = cid
                }
            }
        }
        if (targetMsgId <= 0L || targetContactId <= 0L) return false
        return upsertReaction(
            context = context,
            contactId = targetContactId,
            channel = channel,
            targetMessageId = targetMsgId,
            sender = if (fromMe) OUTGOING_SENDER else sender,
            emoji = cleanEmoji,
            isOutgoing = fromMe,
            remove = remove,
            timestampMs = timestampMs,
            notify = false,
        )
    }

    /**
     * Exports messages since [sinceMs] (e.g. incoming & mobile-sent SMS) as gateway-compatible JSON
     * objects so Relay Desktop receives every message whenever the phone is connected or reconnects.
     */
    fun exportMessagesForSync(
        context: Context,
        sinceMs: Long,
        channelFilter: String = "",
        limit: Int = 300,
    ): List<org.json.JSONObject> {
        val database = db(context)
        val cap = limit.coerceIn(1, 500)
        val cleanChannel = channelFilter.trim().uppercase()
        val args = if (cleanChannel.isNotEmpty()) {
            arrayOf(sinceMs.toString(), cleanChannel)
        } else {
            arrayOf(sinceMs.toString())
        }
        val chClause = if (cleanChannel.isNotEmpty()) "AND m.channel = ?" else ""
        val out = ArrayList<org.json.JSONObject>()
        database.rawQuery(
            """
            SELECT m.id, m.channel, m.conversation_key, m.sender, m.body, m.timestamp,
                   m.is_outgoing, m.reply_to_sender, m.reply_to_text,
                   c.display_name, c.is_pinned, c.is_archived,
                   COALESCE((SELECT i.phone_or_handle FROM identities i
                             WHERE i.contact_id = m.contact_id AND i.channel = m.channel
                             ORDER BY LENGTH(i.phone_or_handle) DESC LIMIT 1), '') AS phone_handle,
                   COALESCE((SELECT i.external_key FROM identities i
                             WHERE i.contact_id = m.contact_id AND i.channel = m.channel
                             ORDER BY LENGTH(i.external_key) DESC LIMIT 1), '') AS ext_key, m.gateway_id, m.client_message_id
            FROM messages m
            JOIN contacts c ON c.id = m.contact_id
            WHERE m.timestamp > ? AND m.state NOT IN ('queued','sending','failed','unconfirmed') $chClause
            ORDER BY m.timestamp ASC, m.id ASC
            LIMIT $cap
            """.trimIndent(),
            args,
        ).use { cur ->
            while (cur.moveToNext()) {
                val body = cur.getString(4).orEmpty().trim()
                if (body.isEmpty()) continue
                val ch = cur.getString(1).orEmpty().ifBlank { "SMS" }
                val convKey = cur.getString(2).orEmpty()
                val sender = cur.getString(3).orEmpty()
                val tsMs = cur.getLong(5)
                val fromMe = cur.getInt(6) != 0
                val replySender = if (cur.isNull(7)) "" else cur.getString(7).orEmpty()
                val replyText = if (cur.isNull(8)) "" else cur.getString(8).orEmpty()
                val dispName = cur.getString(9).orEmpty()
                val isPinned = cur.getInt(10) != 0
                val isArchived = cur.getInt(11) != 0
                val phoneHandle = cur.getString(12).orEmpty()
                val extKey = cur.getString(13).orEmpty()
                val digits = normalizePhoneDigits(phoneHandle).ifBlank { normalizePhoneDigits(convKey) }
                val chatJid = extKey.ifBlank { digits.ifBlank { convKey } }
                val dirTag = if (fromMe) "out" else "in"
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest("$ch|$dirTag|$chatJid|${tsMs / 1000L}|$body".toByteArray(Charsets.UTF_8))
                    .take(10)
                    .joinToString("") { "%02x".format(it) }
                out.add(
                    org.json.JSONObject()
                        .put("client_message_id", cur.getString(15).orEmpty())
                        .put("msg_id", cur.getString(14).orEmpty().ifBlank {
                            if (ch == "SMS" && fromMe && !cur.isNull(15)) "sms:client:${cur.getString(15)}"
                            else "${ch.lowercase()}:$dirTag:${tsMs / 1000L}:$digest"
                        })
                        .put("channel", ch)
                        .put("chat_jid", chatJid)
                        .put("chat_phone", digits)
                        .put("chat_name", dispName)
                        .put("sender", if (fromMe) OUTGOING_SENDER else sender.ifBlank { dispName })
                        .put("text", body)
                        .put("ts_unix", tsMs / 1000L)
                        .put("ts_ms", tsMs)
                        .put("from_me", fromMe)
                        .put("reply_to_sender", replySender)
                        .put("reply_to_text", replyText)
                        .put("is_pinned", isPinned)
                        .put("is_archived", isArchived),
                )
            }
        }
        return out
    }
}
