package de.mm20.launcher2.ui.starship.relay

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory cached contact thumbnail lookup by phone/handle using Android's
 * [ContactsContract.PhoneLookup.CONTENT_FILTER_URI].
 *
 * Privacy: never logs contact names, phone numbers, or photo URIs.
 */
object RelayAvatars {
    private const val MIN_MATCH_DIGITS = 8

    private sealed interface CacheEntry {
        data class Hit(val uri: Uri) : CacheEntry
        data object Miss : CacheEntry
    }

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    /**
     * Digits-normalizes a phone number or JID (strips any `@domain` and `:device` suffix first,
     * then keeps only ASCII/Unicode digits).
     */
    fun normalizeDigits(raw: String): String {
        val beforeAt = raw.substringBefore('@')
        val userPart = if (raw.contains('@')) beforeAt.substringBefore(':') else beforeAt
        return userPart.filter { it.isDigit() }
    }

    /**
     * Compares two digits-normalized strings on their trailing [MIN_MATCH_DIGITS] digits
     * so international and local variants (e.g. `+336…`, `336…`, `06…`) match.
     */
    fun digitsMatch(a: String, b: String): Boolean {
        if (a.length < MIN_MATCH_DIGITS || b.length < MIN_MATCH_DIGITS) return false
        return a.takeLast(MIN_MATCH_DIGITS) == b.takeLast(MIN_MATCH_DIGITS)
    }

    /**
     * Non-blocking cache peek for UI initial state; performs zero I/O.
     */
    fun peekCached(phoneOrHandle: String): Uri? {
        val digits = normalizeDigits(phoneOrHandle)
        if (digits.length < MIN_MATCH_DIGITS) return null
        return (cache[digits] as? CacheEntry.Hit)?.uri
    }

    /**
     * Non-blocking cache peek across a contact's known identities; performs zero I/O.
     */
    fun peekCachedForContact(contact: RelayContact): Uri? {
        for (candidate in candidateHandles(contact)) {
            val hit = peekCached(candidate)
            if (hit != null) return hit
        }
        return null
    }

    /**
     * Resolves a contact thumbnail [Uri] for [phoneOrHandle], using the in-memory cache first.
     * Call off the main thread. Returns `null` when unavailable so callers render a monogram.
     */
    fun resolvePhotoUri(context: Context, phoneOrHandle: String): Uri? {
        val queryDigits = normalizeDigits(phoneOrHandle)
        if (queryDigits.length < MIN_MATCH_DIGITS) return null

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

    /**
     * Resolves a contact thumbnail [Uri] across all identities of [contact].
     * Call off the main thread.
     */
    fun resolveForContact(context: Context, contact: RelayContact): Uri? {
        for (candidate in candidateHandles(contact)) {
            val uri = resolvePhotoUri(context, candidate)
            if (uri != null) return uri
        }
        return null
    }

    private fun candidateHandles(contact: RelayContact): List<String> {
        val out = ArrayList<String>(contact.identities.size * 3)
        for (id in contact.identities) {
            if (id.phoneOrHandle.isNotBlank()) out.add(id.phoneOrHandle)
        }
        for (id in contact.identities) {
            if (id.conversationKey.isNotBlank()) out.add(id.conversationKey)
        }
        for (id in contact.identities) {
            if (id.rawTitle.isNotBlank()) out.add(id.rawTitle)
        }
        return out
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
        } catch (_: SecurityException) {
            null
        } catch (_: Throwable) {
            null
        }
    }
}
