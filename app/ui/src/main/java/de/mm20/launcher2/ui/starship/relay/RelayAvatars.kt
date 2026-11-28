package de.mm20.launcher2.ui.starship.relay

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.ContactsContract
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Contact avatar and metadata lookup:
 * 1. Disk-cached bitmaps extracted directly from incoming notifications (`filesDir/relay_avatars`).
 * 2. In-memory cached `ContactsContract` lookup by phone number (`PhoneLookup`) AND display name.
 * Call resolution methods off the main thread.
 */
object RelayAvatars {
    private const val AVATAR_DIR = "relay_avatars"
    private const val MAX_AVATAR_PX = 192

    private sealed interface CacheEntry {
        data class Hit(val uri: Uri) : CacheEntry
        data object Miss : CacheEntry
    }

    private val phoneCache = ConcurrentHashMap<String, CacheEntry>()
    private val nameCache = ConcurrentHashMap<String, CacheEntry>()
    private val phoneToNameCache = ConcurrentHashMap<String, String>()

    fun normalizeDigits(raw: String): String = normalizePhoneDigits(raw)

    fun digitsMatch(a: String, b: String): Boolean = phoneDigitsMatch(a, b)

    /**
     * Saves a contact avatar bitmap extracted from a notification to `filesDir/relay_avatars/`
     * and updates [RelayStore] with its local file path.
     */
    fun saveNotificationAvatar(context: Context, contactId: Long, bitmap: Bitmap): String? {
        if (contactId <= 0L || bitmap.width <= 0 || bitmap.height <= 0) return null
        return try {
            val dir = File(context.applicationContext.filesDir, AVATAR_DIR)
            if (!dir.exists()) dir.mkdirs()

            val scaled = if (bitmap.width > MAX_AVATAR_PX || bitmap.height > MAX_AVATAR_PX) {
                val ratio = minOf(
                    MAX_AVATAR_PX.toFloat() / bitmap.width.toFloat(),
                    MAX_AVATAR_PX.toFloat() / bitmap.height.toFloat(),
                )
                Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * ratio).toInt().coerceAtLeast(1),
                    (bitmap.height * ratio).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                bitmap
            }

            val tmpFile = File(dir, ".contact_${contactId}_${System.nanoTime()}.tmp")
            val finalFile = File(dir, "contact_$contactId.jpg")
            FileOutputStream(tmpFile).use { fos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 86, fos)
                fos.fd.sync()
            }
            if (scaled !== bitmap) scaled.recycle()

            if (!tmpFile.renameTo(finalFile)) {
                finalFile.delete()
                if (!tmpFile.renameTo(finalFile)) {
                    tmpFile.delete()
                    return null
                }
            }
            RelayStore.updateContactAvatarPath(context.applicationContext, contactId, finalFile.absolutePath)
            finalFile.absolutePath
        } catch (_: Throwable) {
            null
        }
    }

    /** Non-blocking cache lookup for initial UI state. */
    fun peekCached(phoneOrHandle: String): Uri? {
        val digits = normalizeDigits(phoneOrHandle)
        if (digits.length < RELAY_MIN_MATCH_DIGITS) return null
        return (phoneCache[digits] as? CacheEntry.Hit)?.uri
    }

    /** Non-blocking cache lookup across a contact's known identities and display name. */
    fun peekCachedForContact(contact: RelayContact): Uri? {
        candidateHandles(contact).firstNotNullOfOrNull(::peekCached)?.let { return it }
        val nameKey = contact.displayName.trim().lowercase()
        if (nameKey.isNotEmpty()) {
            (nameCache[nameKey] as? CacheEntry.Hit)?.uri?.let { return it }
        }
        return null
    }

    /** Resolves a contact thumbnail [Uri] for [phoneOrHandle] off the main thread. */
    fun resolvePhotoUri(context: Context, phoneOrHandle: String): Uri? {
        val queryDigits = normalizeDigits(phoneOrHandle)
        if (queryDigits.length < RELAY_MIN_MATCH_DIGITS) return null

        phoneCache[queryDigits]?.let { entry ->
            return (entry as? CacheEntry.Hit)?.uri
        }

        val appContext = context.applicationContext
        val resolved = queryPhoneLookup(appContext, queryDigits, queryDigits)
            ?: if (queryDigits.length >= 10) {
                queryPhoneLookup(appContext, queryDigits, "+$queryDigits")
            } else {
                null
            }

        phoneCache[queryDigits] = if (resolved != null) CacheEntry.Hit(resolved) else CacheEntry.Miss
        return resolved
    }

    /** Resolves a contact thumbnail [Uri] by exact case-insensitive display name off the main thread. */
    fun resolvePhotoUriByName(context: Context, displayName: String): Uri? {
        val trimmed = displayName.trim()
        if (trimmed.length < 2) return null
        val key = trimmed.lowercase()

        nameCache[key]?.let { entry ->
            return (entry as? CacheEntry.Hit)?.uri
        }

        val resolved = queryContactByDisplayName(context.applicationContext, trimmed)
        nameCache[key] = if (resolved != null) CacheEntry.Hit(resolved) else CacheEntry.Miss
        return resolved
    }

    /** Resolves a contact thumbnail [Uri] across all identities and display name of [contact] off the main thread. */
    fun resolveForContact(context: Context, contact: RelayContact): Uri? {
        candidateHandles(contact).firstNotNullOfOrNull { resolvePhotoUri(context, it) }?.let { return it }
        resolvePhotoUriByName(context, contact.displayName)?.let { return it }
        for (id in contact.identities) {
            if (id.rawTitle.isNotBlank() && !id.rawTitle.equals(contact.displayName, ignoreCase = true)) {
                resolvePhotoUriByName(context, id.rawTitle)?.let { return it }
            }
        }
        return null
    }

    /** Resolves a contact's display name from Android Contacts given a phone number (used for SMS sync). */
    fun resolveNameByPhone(context: Context, phone: String): String? {
        val digits = normalizeDigits(phone)
        if (digits.length < RELAY_MIN_MATCH_DIGITS) return null
        phoneToNameCache[digits]?.let { return it.ifBlank { null } }

        val appContext = context.applicationContext
        val name = queryDisplayNameByPhone(appContext, phone.trim())
            ?: queryDisplayNameByPhone(appContext, digits)
            ?: if (digits.length >= 10) queryDisplayNameByPhone(appContext, "+$digits") else null
        phoneToNameCache[digits] = name.orEmpty()
        return name
    }

    /** Extracts a phone number from a `MessagingStyle` `Person.uri` (`tel:...` or `content://com.android.contacts/...`). */
    fun resolvePhoneFromPersonUri(context: Context, uriStr: String?): String {
        val raw = uriStr?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        if (raw.startsWith("tel:", ignoreCase = true)) {
            return normalizeDigits(Uri.decode(raw.removePrefix("tel:")))
        }
        if (!raw.startsWith("content://", ignoreCase = true)) return ""
        return try {
            val contactUri = ContactsContract.Contacts.lookupContact(context.contentResolver, Uri.parse(raw))
                ?: return ""
            val contactId = contactUri.lastPathSegment ?: return ""
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
                arrayOf(contactId),
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) normalizeDigits(cursor.getString(0).orEmpty()) else ""
            }.orEmpty()
        } catch (_: Throwable) {
            ""
        }
    }

    private fun candidateHandles(contact: RelayContact): List<String> =
        buildList(contact.identities.size * 4) {
            for (id in contact.identities) {
                if (id.phoneOrHandle.isNotBlank()) add(id.phoneOrHandle)
            }
            for (id in contact.identities) {
                if (id.externalKey.isNotBlank() && !id.externalKey.endsWith("@lid", ignoreCase = true) && !id.externalKey.startsWith("tg:", ignoreCase = true)) {
                    add(id.externalKey)
                }
            }
            for (id in contact.identities) {
                if (id.conversationKey.isNotBlank() && !looksLikeBase64Hash(id.conversationKey)) {
                    add(id.conversationKey)
                }
            }
            for (id in contact.identities) {
                if (id.rawTitle.isNotBlank()) add(id.rawTitle)
            }
        }

    private fun queryPhoneLookup(
        context: Context,
        queryDigits: String,
        filterValue: String,
    ): Uri? {
        val lookupUri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(filterValue),
        )
        val projection = arrayOf(
            ContactsContract.PhoneLookup.NUMBER,
            ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI,
        )
        return try {
            context.contentResolver.query(lookupUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val number = cursor.getString(0) ?: continue
                    val photoUriStr = cursor.getString(1)
                    if (photoUriStr.isNullOrBlank()) continue
                    if (digitsMatch(queryDigits, normalizeDigits(number))) {
                        return Uri.parse(photoUriStr)
                    }
                }
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun queryDisplayNameByPhone(context: Context, filterValue: String): String? {
        val lookupUri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(filterValue),
        )
        return try {
            context.contentResolver.query(
                lookupUri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.trim()?.takeIf { it.isNotBlank() } else null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun queryContactByDisplayName(context: Context, displayName: String): Uri? {
        val filterUri = Uri.withAppendedPath(
            ContactsContract.Contacts.CONTENT_FILTER_URI,
            Uri.encode(displayName),
        )
        val projection = arrayOf(
            ContactsContract.Contacts.DISPLAY_NAME,
            ContactsContract.Contacts.PHOTO_THUMBNAIL_URI,
        )
        return try {
            context.contentResolver.query(filterUri, projection, null, null, null)?.use { cursor ->
                var fallbackUri: Uri? = null
                while (cursor.moveToNext()) {
                    val name = cursor.getString(0)?.trim().orEmpty()
                    val photoUriStr = cursor.getString(1)
                    if (photoUriStr.isNullOrBlank()) continue
                    if (name.equals(displayName, ignoreCase = true)) {
                        return Uri.parse(photoUriStr)
                    }
                    // Also allow matching first-name-only WA/TG display names if unambiguous prefix match
                    if (fallbackUri == null && name.startsWith("$displayName ", ignoreCase = true)) {
                        fallbackUri = Uri.parse(photoUriStr)
                    }
                }
                fallbackUri
            }
        } catch (_: Throwable) {
            null
        }
    }
}
