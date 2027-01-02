package de.mm20.launcher2.ui.starship.relay

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Contacts
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.channels.Channel

/** Reconcile only unambiguous phone matches. Never infer a number from a provider ID. */
internal object RelayContactStars {
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start(context: Context) {
        // Observe roster changes without scanning the phone book on every message poll.
        scope.launch {
            RelayStore.contacts.map { rows ->
                rows.associate { it.id to Triple(it.isPinned, it.isArchived, it.identities) }
            }.distinctUntilChanged().collect { schedule() }
        }
        scope.launch {
            val observer = object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) = schedule()
            }
            var watching = false
            for (event in changes) {
                delay(400)
                if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) continue
                try {
                    if (!watching) {
                        context.contentResolver.registerContentObserver(Contacts.CONTENT_URI, true, observer)
                        watching = true
                    }
                    reconcile(context)
                } catch (e: Exception) {
                    Log.w("RelayContactStars", "Sync deferred: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun schedule() { changes.trySend(Unit) }

    internal fun digits(value: String): String? {
        if (value.any { !it.isDigit() && it !in "+ ().-" }) return null
        return value.filter(Char::isDigit).takeIf { it.length in 9..15 }
    }

    internal fun match(contact: RelayContact, owners: Map<String, Set<Long>>): Long? {
        if (contact.isArchived || contact.identities.any { id ->
                listOf(id.externalKey, id.conversationKey).any {
                    it.startsWith("group:") || it.endsWith("@g.us") || it.startsWith("tg:100")
                }
            }) return null
        return contact.identities.flatMap { id ->
            val number = directSmsNumber(id) ?: run {
                if (id.channel == RelayChannel.SMS) id.conversationKey else ""
            }
            owners[digits(number)].orEmpty()
        }.toSet().singleOrNull()
    }

    // First link keeps favorites from either side. Subsequently the changed side wins.
    internal fun target(previous: Boolean?, pinned: Boolean, starred: Boolean): Boolean =
        if (previous == null) pinned || starred else if (pinned != previous) pinned else starred

    private fun reconcile(context: Context) {
        val resolver = context.contentResolver
        val owners = mutableMapOf<String, MutableSet<Long>>()
        val stars = mutableMapOf<Long, Boolean>()
        resolver.query(Phone.CONTENT_URI, arrayOf(Phone.CONTACT_ID, Phone.NORMALIZED_NUMBER,
            Phone.NUMBER, Phone.STARRED), null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                stars[id] = cursor.getInt(3) != 0
                for (column in 1..2) {
                    val number = digits(cursor.getString(column).orEmpty()) ?: continue
                    owners.getOrPut(number) { mutableSetOf() }.add(id)
                }
            }
        } ?: return
        val prefs = context.getSharedPreferences("RelayContactStars", Context.MODE_PRIVATE)
        val edit = prefs.edit()
        val writable = context.checkSelfPermission(Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED
        val links = RelayStore.contacts.value.groupBy { match(it, owners) }
        for ((id, rows) in links) {
            if (id == null) continue
            val row = rows.singleOrNull() ?: continue
            val key = "${row.id}:$id"
            val previous = if (prefs.contains(key)) prefs.getBoolean(key, false) else null
            val starred = stars.getValue(id)
            val wanted = target(previous, row.isPinned, starred)
            if (wanted != starred) {
                if (!writable) continue
                val values = ContentValues().apply { put(Contacts.STARRED, if (wanted) 1 else 0) }
                if (resolver.update(ContentUris.withAppendedId(Contacts.CONTENT_URI, id), values,
                        "${Contacts.STARRED}=?", arrayOf(if (starred) "1" else "0")) != 1) continue
            } else if (wanted != row.isPinned) {
                RelayStore.setContactPinned(context, row.id, wanted)
            }
            if (previous != wanted) edit.putBoolean(key, wanted)
        }
        edit.apply()
    }
}
