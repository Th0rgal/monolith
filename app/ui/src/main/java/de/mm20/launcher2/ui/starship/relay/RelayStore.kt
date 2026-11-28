package de.mm20.launcher2.ui.starship.relay

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import de.mm20.launcher2.ui.starship.paloma.PalomaConfig
import de.mm20.launcher2.ui.starship.paloma.PalomaMcpClients
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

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
        fun fromCode(code: String): RelayChannel = entries.firstOrNull { it.code == code } ?: SMS
    }
}

data class RelayIdentity(
    val id: Long,
    val contactId: Long,
    val channel: RelayChannel,
    val conversationKey: String,
    val rawTitle: String,
    val phoneOrHandle: String = "",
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
)

data class RelayContact(
    val id: Long,
    val displayName: String,
    val identities: List<RelayIdentity>,
    val lastMessage: RelayMessage?,
    val unreadLocalCount: Int,
    val hasUnacknowledgedRemote: Boolean,
)

/**
 * Local SQLite store for Relay unified messaging (WhatsApp, Signal, Telegram, SMS).
 * Supports multi-identity contact merging, stealth read tracking (zero read receipt),
 * and background retention of WhatsApp/SMS messages to spark-memory (Hindsight).
 */
object RelayStore {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var dbHelper: RelayDbHelper? = null

    private val _contacts = MutableStateFlow<List<RelayContact>>(emptyList())
    val contacts: StateFlow<List<RelayContact>> = _contacts.asStateFlow()

    private val _messagesVersion = MutableStateFlow(0L)
    val messagesVersion: StateFlow<Long> = _messagesVersion.asStateFlow()

    private const val MESSAGE_COLUMNS =
        "id, contact_id, channel, conversation_key, sender, body, timestamp, " +
            "is_outgoing, is_read_locally, is_read_receipt_sent, " +
            "kind, ephemeral, state, media_sha256, media_path"

    @Synchronized
    fun init(context: Context) {
        if (dbHelper == null) {
            dbHelper = RelayDbHelper(context.applicationContext, version = 2)
            refreshContacts()
        }
    }

    private fun db(context: Context): SQLiteDatabase {
        init(context)
        return dbHelper!!.writableDatabase
    }

    fun ingestIncomingMessage(
        context: Context,
        channel: RelayChannel,
        conversationKey: String,
        rawTitle: String,
        sender: String,
        body: String,
        timestamp: Long,
        phoneOrHandle: String = "",
        hasNotificationImage: Boolean = false,
    ) {
        if (body.isBlank() && !hasNotificationImage) return
        val database = db(context)
        val contactId = findOrCreateContactForIdentity(database, channel, conversationKey, rawTitle, phoneOrHandle)

        // Deduplicate by (contactId, channel, sender, body, timestamp within 3s)
        val dupCursor = database.rawQuery(
            "SELECT id FROM messages WHERE contact_id=? AND channel=? AND body=? AND ABS(timestamp - ?) < 3000 LIMIT 1",
            arrayOf(contactId.toString(), channel.code, body, timestamp.toString()),
        )
        val isDup = dupCursor.use { it.moveToFirst() }
        if (isDup) return

        val attachment = RelayAttachments.classify(
            channel = channel,
            text = body,
            hasNotificationImage = hasNotificationImage,
        )

        val cv = ContentValues().apply {
            put("contact_id", contactId)
            put("channel", channel.code)
            put("conversation_key", conversationKey)
            put("sender", sender.ifBlank { rawTitle })
            put("body", body)
            put("timestamp", timestamp)
            put("is_outgoing", 0)
            put("is_read_locally", 0)
            put("is_read_receipt_sent", 0)
            put("kind", attachment.kind.dbValue)
            put("ephemeral", attachment.ephemeral.dbValue)
            put("state", attachment.state.dbValue)
            putNull("media_sha256")
            putNull("media_path")
        }
        database.insert("messages", null, cv)
        refreshContacts()
        _messagesVersion.value = System.currentTimeMillis()

        // Sync WhatsApp & SMS to spark-memory (Signal & Telegram already have live collectors on spark)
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
    }

    fun recordOutgoingMessage(
        context: Context,
        contactId: Long,
        channel: RelayChannel,
        conversationKey: String,
        body: String,
    ) {
        val database = db(context)
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("contact_id", contactId)
            put("channel", channel.code)
            put("conversation_key", conversationKey)
            put("sender", "Thomas")
            put("body", body)
            put("timestamp", now)
            put("is_outgoing", 1)
            put("is_read_locally", 1)
            put("is_read_receipt_sent", 1)
            put("kind", RelayAttachments.Kind.TEXT.dbValue)
            put("ephemeral", RelayAttachments.Ephemeral.NONE.dbValue)
            put("state", RelayAttachments.State.FINAL.dbValue)
            putNull("media_sha256")
            putNull("media_path")
        }
        database.insert("messages", null, cv)
        // Replying also acknowledges local unread messages on that channel
        database.execSQL(
            "UPDATE messages SET is_read_locally=1, is_read_receipt_sent=1 WHERE contact_id=? AND channel=?",
            arrayOf(contactId.toString(), channel.code),
        )
        refreshContacts()
        _messagesVersion.value = now
    }

    /**
     * Inserts a mirrored outgoing text message (e.g. sent from the WhatsApp app itself)
     * without altering read/receipt state on incoming messages.
     *
     * Matches an existing identity by trailing digits of [chatJid] against `phone_or_handle`
     * (same last-8-digits rule as [RelayMediaClient]), or creates a contact + identity if none exists.
     * Deduplicates against existing messages on the same channel and conversation within ±5s
     * with equal body.
     */
    fun insertOutgoingMessage(
        context: Context,
        channel: RelayChannel = RelayChannel.WHATSAPP,
        chatJid: String,
        sender: String,
        body: String,
        timestampMs: Long,
    ): Boolean {
        val cleanBody = body.trim()
        if (cleanBody.isEmpty() || chatJid.isBlank() || timestampMs <= 0L) return false

        val jidDigits = RelayMediaClient.extractUserDigits(chatJid)
        val database = db(context)

        var matchedContactId: Long? = null
        var matchedConversationKey: String? = null
        var matchedIdentityId: Long? = null
        var matchedIdentityPhoneBlank = false
        var crossChannelContactId: Long? = null

        database.rawQuery(
            "SELECT id, contact_id, channel, conversation_key, phone_or_handle FROM identities",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val idRowId = c.getLong(0)
                val cid = c.getLong(1)
                val chCode = c.getString(2)
                val convKey = c.getString(3)
                val phoneOrHandle = c.getString(4).orEmpty()

                val phoneDigits = RelayMediaClient.extractUserDigits(phoneOrHandle)
                val convDigits = RelayMediaClient.extractUserDigits(convKey)
                val phoneMatches = RelayMediaClient.digitsMatch(jidDigits, phoneDigits)
                val convMatches = convKey == chatJid || RelayMediaClient.digitsMatch(jidDigits, convDigits)

                if (chCode == channel.code && (phoneMatches || convMatches)) {
                    matchedContactId = cid
                    matchedConversationKey = convKey
                    matchedIdentityId = idRowId
                    matchedIdentityPhoneBlank = phoneOrHandle.isBlank()
                    if (phoneMatches) break
                } else if (crossChannelContactId == null && phoneMatches) {
                    crossChannelContactId = cid
                }
            }
        }

        if (matchedContactId == null && crossChannelContactId == null && jidDigits.length < 8) {
            return false
        }

        val displayName = resolveOutgoingDisplayName(sender, chatJid)
        val contactId: Long
        val resolvedConversationKey: String

        val resolvedMatchedContactId = matchedContactId
        val resolvedMatchedConversationKey = matchedConversationKey
        val resolvedMatchedIdentityId = matchedIdentityId

        if (resolvedMatchedContactId != null && resolvedMatchedConversationKey != null) {
            contactId = resolvedMatchedContactId
            resolvedConversationKey = resolvedMatchedConversationKey
            if (matchedIdentityPhoneBlank && resolvedMatchedIdentityId != null && jidDigits.isNotEmpty()) {
                val updateCv = ContentValues().apply { put("phone_or_handle", jidDigits) }
                database.update("identities", updateCv, "id=?", arrayOf(resolvedMatchedIdentityId.toString()))
            }
        } else {
            contactId = crossChannelContactId ?: run {
                val contactCv = ContentValues().apply { put("display_name", displayName) }
                database.insert("contacts", null, contactCv)
            }
            resolvedConversationKey = chatJid
            val idCv = ContentValues().apply {
                put("contact_id", contactId)
                put("channel", channel.code)
                put("conversation_key", resolvedConversationKey)
                put("raw_title", displayName)
                put("phone_or_handle", jidDigits)
            }
            database.insert("identities", null, idCv)
        }

        val dupCursor = database.rawQuery(
            "SELECT id FROM messages WHERE contact_id=? AND channel=? " +
                "AND (conversation_key=? OR conversation_key=?) " +
                "AND body=? AND ABS(timestamp - ?) <= 5000 LIMIT 1",
            arrayOf(
                contactId.toString(),
                channel.code,
                resolvedConversationKey,
                chatJid,
                cleanBody,
                timestampMs.toString(),
            ),
        )
        val isDup = dupCursor.use { it.moveToFirst() }
        if (isDup) return false

        val cv = ContentValues().apply {
            put("contact_id", contactId)
            put("channel", channel.code)
            put("conversation_key", resolvedConversationKey)
            put("sender", "Thomas")
            put("body", cleanBody)
            put("timestamp", timestampMs)
            put("is_outgoing", 1)
            put("is_read_locally", 1)
            put("is_read_receipt_sent", 1)
            put("kind", RelayAttachments.Kind.TEXT.dbValue)
            put("ephemeral", RelayAttachments.Ephemeral.NONE.dbValue)
            put("state", RelayAttachments.State.FINAL.dbValue)
            putNull("media_sha256")
            putNull("media_path")
        }
        database.insert("messages", null, cv)
        refreshContacts()
        _messagesVersion.value = maxOf(_messagesVersion.value + 1L, System.currentTimeMillis())
        return true
    }

    internal fun isBarePhoneNumber(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.contains('@')) return true
        val stripped = trimmed.filter { it !in "+- ()._" }
        return stripped.isNotEmpty() && stripped.all { it.isDigit() }
    }

    internal fun resolveOutgoingDisplayName(sender: String, chatJid: String): String {
        val trimmed = sender.trim()
        if (!isBarePhoneNumber(trimmed)) return trimmed
        val digits = RelayMediaClient.extractUserDigits(chatJid)
        return digits.ifBlank { chatJid.substringBefore('@').ifBlank { chatJid } }
    }

    fun markReadLocally(context: Context, contactId: Long) {
        val database = db(context)
        database.execSQL(
            "UPDATE messages SET is_read_locally=1 WHERE contact_id=? AND is_read_locally=0",
            arrayOf(contactId.toString()),
        )
        refreshContacts()
        _messagesVersion.value = System.currentTimeMillis()
    }

    fun markReadReceiptSent(context: Context, contactId: Long) {
        val database = db(context)
        database.execSQL(
            "UPDATE messages SET is_read_locally=1, is_read_receipt_sent=1 WHERE contact_id=?",
            arrayOf(contactId.toString()),
        )
        refreshContacts()
        _messagesVersion.value = System.currentTimeMillis()
    }

    fun mergeContacts(context: Context, sourceContactId: Long, targetContactId: Long) {
        if (sourceContactId == targetContactId) return
        val database = db(context)
        database.beginTransaction()
        try {
            database.execSQL(
                "UPDATE identities SET contact_id=? WHERE contact_id=?",
                arrayOf(targetContactId.toString(), sourceContactId.toString()),
            )
            database.execSQL(
                "UPDATE messages SET contact_id=? WHERE contact_id=?",
                arrayOf(targetContactId.toString(), sourceContactId.toString()),
            )
            database.execSQL("DELETE FROM contacts WHERE id=?", arrayOf(sourceContactId.toString()))
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
        refreshContacts()
        _messagesVersion.value = System.currentTimeMillis()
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
    )

    fun getMessagesForContact(context: Context, contactId: Long): List<RelayMessage> {
        val database = db(context)
        val out = mutableListOf<RelayMessage>()
        val c = database.rawQuery(
            "SELECT $MESSAGE_COLUMNS " +
                "FROM messages WHERE contact_id=? ORDER BY timestamp ASC LIMIT 200",
            arrayOf(contactId.toString()),
        )
        c.use {
            while (it.moveToNext()) {
                out.add(readMessageRow(it))
            }
        }
        return out
    }

    fun getMessageById(context: Context, msgId: Long): RelayMessage? {
        val database = db(context)
        val c = database.rawQuery(
            "SELECT $MESSAGE_COLUMNS FROM messages WHERE id=? LIMIT 1",
            arrayOf(msgId.toString()),
        )
        return c.use { if (it.moveToFirst()) readMessageRow(it) else null }
    }

    fun updateMediaState(
        context: Context,
        msgId: Long,
        state: String,
        sha256: String?,
        path: String?,
    ) {
        val database = db(context)
        val cv = ContentValues().apply {
            put("state", state)
            put("media_sha256", sha256)
            put("media_path", path)
        }
        database.update("messages", cv, "id=?", arrayOf(msgId.toString()))
        refreshContacts()
        _messagesVersion.value = maxOf(_messagesVersion.value + 1L, System.currentTimeMillis())
    }

    fun updateMediaState(
        context: Context,
        msgId: Long,
        state: RelayAttachments.State,
        sha256: String?,
        path: String?,
    ) = updateMediaState(context, msgId, state.dbValue, sha256, path)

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
        val c = if (contactId != null) {
            database.rawQuery(
                "SELECT $MESSAGE_COLUMNS " +
                    "FROM messages WHERE contact_id=? AND state='placeholder' ORDER BY timestamp DESC LIMIT 200",
                arrayOf(contactId.toString()),
            )
        } else {
            database.rawQuery(
                "SELECT $MESSAGE_COLUMNS " +
                    "FROM messages WHERE state='placeholder' ORDER BY timestamp DESC LIMIT 200",
                null,
            )
        }
        c.use {
            while (it.moveToNext()) {
                out.add(readMessageRow(it))
            }
        }
        return out
    }

    fun latestPlaceholderTimestampMs(context: Context): Long? {
        val database = db(context)
        val c = database.rawQuery(
            "SELECT MAX(timestamp) FROM messages WHERE state='placeholder'",
            null,
        )
        return c.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
    }

    private fun findOrCreateContactForIdentity(
        database: SQLiteDatabase,
        channel: RelayChannel,
        conversationKey: String,
        rawTitle: String,
        phoneOrHandle: String,
    ): Long {
        // 1. Exact identity match
        val c1 = database.rawQuery(
            "SELECT contact_id FROM identities WHERE channel=? AND conversation_key=? LIMIT 1",
            arrayOf(channel.code, conversationKey),
        )
        val existing = c1.use { if (it.moveToFirst()) it.getLong(0) else null }
        if (existing != null) return existing

        // 2. Auto-merge by normalized display name (e.g. "Fricoben" on Telegram + Signal)
        val normTitle = rawTitle.trim()
        val c2 = database.rawQuery(
            "SELECT id FROM contacts WHERE LOWER(display_name)=LOWER(?) LIMIT 1",
            arrayOf(normTitle),
        )
        val contactId = c2.use { if (it.moveToFirst()) it.getLong(0) else null } ?: run {
            val cv = ContentValues().apply { put("display_name", normTitle.ifBlank { conversationKey }) }
            database.insert("contacts", null, cv)
        }

        val idCv = ContentValues().apply {
            put("contact_id", contactId)
            put("channel", channel.code)
            put("conversation_key", conversationKey)
            put("raw_title", normTitle)
            put("phone_or_handle", phoneOrHandle)
        }
        database.insert("identities", null, idCv)
        return contactId
    }

    fun refreshContacts() {
        val helper = dbHelper ?: return
        val database = helper.readableDatabase
        val contactRows = mutableListOf<Pair<Long, String>>()
        database.rawQuery("SELECT id, display_name FROM contacts", null).use { c ->
            while (c.moveToNext()) contactRows.add(c.getLong(0) to c.getString(1))
        }

        val identitiesByContact = mutableMapOf<Long, MutableList<RelayIdentity>>()
        database.rawQuery("SELECT id, contact_id, channel, conversation_key, raw_title, phone_or_handle FROM identities", null).use { c ->
            while (c.moveToNext()) {
                val idObj = RelayIdentity(
                    id = c.getLong(0),
                    contactId = c.getLong(1),
                    channel = RelayChannel.fromCode(c.getString(2)),
                    conversationKey = c.getString(3),
                    rawTitle = c.getString(4),
                    phoneOrHandle = c.getString(5).orEmpty(),
                )
                identitiesByContact.getOrPut(idObj.contactId) { mutableListOf() }.add(idObj)
            }
        }

        val result = contactRows.map { (cid, name) ->
            var lastMsg: RelayMessage? = null
            database.rawQuery(
                "SELECT $MESSAGE_COLUMNS " +
                    "FROM messages WHERE contact_id=? ORDER BY timestamp DESC LIMIT 1",
                arrayOf(cid.toString()),
            ).use { c ->
                if (c.moveToFirst()) {
                    lastMsg = readMessageRow(c)
                }
            }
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
                displayName = name,
                identities = identitiesByContact[cid].orEmpty(),
                lastMessage = lastMsg,
                unreadLocalCount = unreadLocal,
                hasUnacknowledgedRemote = unackRemote > 0,
            )
        }.sortedByDescending { it.lastMessage?.timestamp ?: 0L }

        _contacts.value = result
    }

    private class RelayDbHelper(
        context: Context,
        version: Int = 2,
    ) : SQLiteOpenHelper(context, "relay_inbox.db", null, version) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE contacts (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    display_name TEXT NOT NULL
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
                    phone_or_handle TEXT DEFAULT ''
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
                    media_path TEXT
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX idx_msg_contact_ts ON messages(contact_id, timestamp)")
            db.execSQL("CREATE INDEX idx_msg_state ON messages(contact_id, state)")
            db.execSQL("CREATE INDEX idx_id_chan_key ON identities(channel, conversation_key)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                val existingColumns = mutableSetOf<String>()
                db.rawQuery("PRAGMA table_info(messages)", null).use { c ->
                    val nameIdx = c.getColumnIndex("name")
                    while (c.moveToNext()) {
                        if (nameIdx >= 0) existingColumns.add(c.getString(nameIdx))
                    }
                }
                val v2Columns = listOf(
                    "kind" to "TEXT NOT NULL DEFAULT 'text'",
                    "ephemeral" to "TEXT NOT NULL DEFAULT 'none'",
                    "state" to "TEXT NOT NULL DEFAULT 'final'",
                    "media_sha256" to "TEXT",
                    "media_path" to "TEXT",
                )
                for ((colName, colDef) in v2Columns) {
                    if (colName !in existingColumns) {
                        db.execSQL("ALTER TABLE messages ADD COLUMN $colName $colDef")
                    }
                }
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_msg_state ON messages(contact_id, state)")
            }
        }
    }
}
