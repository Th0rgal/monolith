package de.mm20.launcher2.ui.starship.relay

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory cached contact thumbnail lookup via [ContactsContract.PhoneLookup].
 * Call resolution methods off the main thread.
 */
object RelayAvatars {
    private sealed interface CacheEntry {
        data class Hit(val uri: Uri) : CacheEntry
        data object Miss : CacheEntry
    }

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    fun normalizeDigits(raw: String): String = normalizePhoneDigits(raw)

    fun digitsMatch(a: String, b: String): Boolean = phoneDigitsMatch(a, b)

    /** Non-blocking cache lookup for initial UI state. */
    fun peekCached(phoneOrHandle: String): Uri? {
        val digits = normalizeDigits(phoneOrHandle)
        if (digits.length < RELAY_MIN_MATCH_DIGITS) return null
        return (cache[digits] as? CacheEntry.Hit)?.uri
    }

    /** Non-blocking cache lookup across a contact's known identities. */
    fun peekCachedForContact(contact: RelayContact): Uri? =
        candidateHandles(contact).firstNotNullOfOrNull(::peekCached)

    /** Resolves a contact thumbnail [Uri] for [phoneOrHandle] off the main thread. */
    fun resolvePhotoUri(context: Context, phoneOrHandle: String): Uri? {
        val queryDigits = normalizeDigits(phoneOrHandle)
        if (queryDigits.length < RELAY_MIN_MATCH_DIGITS) return null

        cache[queryDigits]?.let { entry ->
            return (entry as? CacheEntry.Hit)?.uri
        }

        val appContext = context.applicationContext
        val resolved = queryPhoneLookup(appContext, queryDigits, queryDigits)
            ?: if (queryDigits.length >= 10) {
                queryPhoneLookup(appContext, queryDigits, "+$queryDigits")
            } else {
                null
            }

        cache[queryDigits] = if (resolved != null) CacheEntry.Hit(resolved) else CacheEntry.Miss
        return resolved
    }

    /** Resolves a contact thumbnail [Uri] across all identities of [contact] off the main thread. */
    fun resolveForContact(context: Context, contact: RelayContact): Uri? =
        candidateHandles(contact).firstNotNullOfOrNull { resolvePhotoUri(context, it) }

    private fun candidateHandles(contact: RelayContact): List<String> =
        buildList(contact.identities.size * 3) {
            for (id in contact.identities) {
                if (id.phoneOrHandle.isNotBlank()) add(id.phoneOrHandle)
            }
            for (id in contact.identities) {
                if (id.conversationKey.isNotBlank()) add(id.conversationKey)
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
}
