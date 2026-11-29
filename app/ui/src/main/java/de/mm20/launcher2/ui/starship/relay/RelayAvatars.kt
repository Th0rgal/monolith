package de.mm20.launcher2.ui.starship.relay

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Process
import android.provider.ContactsContract
import android.util.DisplayMetrics
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Contact, group, and group-member avatar resolution:
 * 1. Disk-cached JPEGs (`filesDir/relay_avatars/`) from notifications, Android shortcuts, or DGX gateway.
 * 2. LauncherApps `ShortcutInfo` conversation icons (Telegram, WhatsApp, Signal, SMS).
 * 3. DGX Spark `/api/relay/avatar` (real Telegram group photos & member profile photos).
 * 4. `ContactsContract` lookup by phone number (`PhoneLookup`) and display name.
 */
object RelayAvatars {
    private const val AVATAR_DIR = "relay_avatars"
    private const val MAX_AVATAR_PX = 192
    private const val SHORTCUT_CACHE_TTL_MS = 5 * 60 * 1000L
    private const val GATEWAY_AVATAR_MISS_TTL_MS = 10 * 60 * 1000L

    private sealed interface CacheEntry {
        data class Hit(val uri: Uri) : CacheEntry
        data object Miss : CacheEntry
    }

    private data class CachedShortcuts(
        val fetchedAtMs: Long,
        val list: List<ShortcutInfo>,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val backfillRunning = AtomicBoolean(false)

    private val phoneCache = ConcurrentHashMap<String, CacheEntry>()
    private val nameCache = ConcurrentHashMap<String, CacheEntry>()
    private val phoneToNameCache = ConcurrentHashMap<String, String>()
    private val shortcutCache = ConcurrentHashMap<String, CachedShortcuts>()
    private val gatewayMissAtMs = ConcurrentHashMap<String, Long>()
    private val gatewaySyncedContacts = ConcurrentHashMap.newKeySet<Long>()

    fun normalizeDigits(raw: String): String = normalizePhoneDigits(raw)

    fun digitsMatch(a: String, b: String): Boolean = phoneDigitsMatch(a, b)

    private fun avatarDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, AVATAR_DIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun senderKeyHash(senderName: String): String {
        val norm = senderName.trim().lowercase().replace(Regex("\\s+"), " ")
        val digest = MessageDigest.getInstance("SHA-256").digest(norm.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    fun senderAvatarFile(context: Context, senderName: String): File =
        File(avatarDir(context), "sender_${senderKeyHash(senderName)}.jpg")

    /** Saves a bitmap atomically to [finalFile] (scaled to max [MAX_AVATAR_PX]). */
    private fun writeBitmapAtomic(bitmap: Bitmap, finalFile: File): String? {
        if (bitmap.width <= 0 || bitmap.height <= 0) return null
        return try {
            finalFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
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

            val tmpFile = File(finalFile.parentFile, ".tmp_${finalFile.name}_${System.nanoTime()}")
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
            finalFile.absolutePath
        } catch (_: Throwable) {
            null
        }
    }

    /** Saves raw JPEG/PNG bytes (validated as a decodable bitmap) to [finalFile]. */
    private fun writeImageBytesAtomic(bytes: ByteArray, finalFile: File): String? {
        if (bytes.isEmpty()) return null
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        return try {
            writeBitmapAtomic(bmp, finalFile)
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    /**
     * Saves a contact/group avatar bitmap to `filesDir/relay_avatars/contact_<id>.jpg`
     * and updates [RelayStore].
     */
    fun saveNotificationAvatar(context: Context, contactId: Long, bitmap: Bitmap): String? {
        if (contactId <= 0L) return null
        val finalFile = File(avatarDir(context), "contact_$contactId.jpg")
        val path = writeBitmapAtomic(bitmap, finalFile) ?: return null
        RelayStore.updateContactAvatarPath(context.applicationContext, contactId, path)
        return path
    }

    /** Saves a group member's avatar bitmap (from `MessagingStyle.Message.person.icon`) to disk. */
    fun saveSenderAvatar(context: Context, senderName: String, drawable: Drawable): String? {
        val clean = senderName.trim()
        if (clean.length < 2) return null
        val bmp = drawableToBitmap(drawable) ?: return null
        return try {
            writeBitmapAtomic(bmp, senderAvatarFile(context, clean))
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    /** Converts a [Drawable] to a [Bitmap] and saves it as [contactId]'s cached avatar. */
    fun saveDrawableAvatar(context: Context, contactId: Long, drawable: Drawable): String? {
        val bmp = drawableToBitmap(drawable) ?: return null
        return try {
            saveNotificationAvatar(context, contactId, bmp)
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    internal fun drawableToBitmap(drawable: Drawable): Bitmap? {
        if (drawable is BitmapDrawable && drawable.bitmap != null && !drawable.bitmap.isRecycled) {
            return drawable.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        }
        val w = drawable.intrinsicWidth.takeIf { it > 0 } ?: 144
        val h = drawable.intrinsicHeight.takeIf { it > 0 } ?: 144
        if (w <= 0 || h <= 0) return null
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bmp
    }

    /** Non-blocking local lookup for a group member's avatar file. */
    fun peekSenderAvatarFile(
        context: Context,
        senderName: String,
        allContacts: List<RelayContact>,
    ): File? {
        val clean = senderName.trim()
        if (clean.length < 2) return null
        val direct = senderAvatarFile(context, clean)
        if (direct.isFile && direct.length() > 0L) return direct

        // Cross-match against existing DM contacts (e.g. "Benjamin Flores" already has contact_11.jpg)
        val matchedContact = allContacts.firstOrNull { c ->
            c.displayName.trim().equals(clean, ignoreCase = true) &&
                !c.avatarPath.isNullOrBlank() &&
                File(c.avatarPath).isFile
        }
        if (matchedContact?.avatarPath != null) return File(matchedContact.avatarPath)
        return null
    }

    /**
     * Resolves a group member's avatar off the main thread:
     * 1. Local disk cache (`sender_<hash>.jpg` or matching DM contact's avatar).
     * 2. Android `LauncherApps` conversation shortcuts matching `senderName`.
     * 3. DGX Spark `/api/relay/avatar?name=<senderName>` (caches to `sender_<hash>.jpg`).
     * 4. Android Contacts by `DISPLAY_NAME`.
     */
    fun resolveSenderAvatar(
        context: Context,
        senderName: String,
        channel: RelayChannel,
        allContacts: List<RelayContact>,
    ): Any? {
        val clean = senderName.trim()
        if (clean.length < 2) return null
        val appContext = context.applicationContext

        peekSenderAvatarFile(appContext, clean, allContacts)?.let { return it }

        val targetFile = senderAvatarFile(appContext, clean)

        // Try LauncherApps shortcuts for the channel package (e.g., Telegram user shortcut)
        val launcherApps = appContext.getSystemService(LauncherApps::class.java)
        if (launcherApps != null && launcherApps.hasShortcutHostPermission()) {
            val shortcuts = getShortcutsForPackage(launcherApps, channel.packageName)
            val matched = shortcuts.firstOrNull { s ->
                val shortL = s.shortLabel?.toString()?.trim().orEmpty()
                val longL = s.longLabel?.toString()?.trim().orEmpty()
                shortL.equals(clean, ignoreCase = true) || longL.equals(clean, ignoreCase = true)
            }
            if (matched != null) {
                val drawable = runCatching {
                    launcherApps.getShortcutIconDrawable(matched, DisplayMetrics.DENSITY_XXXHIGH)
                }.getOrNull()
                if (drawable != null && saveSenderAvatar(appContext, clean, drawable) != null) {
                    return targetFile
                }
            }
        }

        // Try DGX gateway cached profile photo by display name
        if (fetchGatewayAvatar(appContext, channel.code, "", clean, targetFile)) {
            return targetFile
        }

        // Fallback: Android Contacts display name lookup
        return resolvePhotoUriByName(appContext, clean)
    }

    /** Downloads a contact/group/member avatar JPEG from DGX `/api/relay/avatar` into [targetFile]. */
    fun fetchGatewayAvatar(
        context: Context,
        channelCode: String,
        chatJid: String,
        displayName: String,
        targetFile: File,
    ): Boolean {
        val config = RelayGateway.loadConfig(context) ?: return false
        val cacheKey = "${channelCode.lowercase()}|${chatJid.lowercase()}|${displayName.trim().lowercase()}"
        val now = System.currentTimeMillis()
        gatewayMissAtMs[cacheKey]?.let { missedAt ->
            if (now - missedAt < GATEWAY_AVATAR_MISS_TTL_MS) return false
        }

        val params = buildList {
            if (channelCode.isNotBlank()) add("channel=${URLEncoder.encode(channelCode, "UTF-8")}")
            if (chatJid.isNotBlank()) add("chat_jid=${URLEncoder.encode(chatJid, "UTF-8")}")
            if (displayName.isNotBlank()) add("name=${URLEncoder.encode(displayName.trim(), "UTF-8")}")
        }
        if (params.isEmpty()) return false

        var conn: HttpURLConnection? = null
        return try {
            conn = RelayGateway.openGet(
                url = "${config.baseUrl}/api/relay/avatar?${params.joinToString("&")}",
                token = config.token,
            )
            if (conn.responseCode !in 200..299) {
                gatewayMissAtMs[cacheKey] = now
                return false
            }
            val bytes = conn.inputStream.use { it.readBytes() }
            if (writeImageBytesAtomic(bytes, targetFile) != null) {
                gatewayMissAtMs.remove(cacheKey)
                true
            } else {
                gatewayMissAtMs[cacheKey] = now
                false
            }
        } catch (_: Throwable) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Resolves a conversation avatar directly from Android's `LauncherApps` conversation shortcuts,
     * falling back to the DGX gateway `/api/relay/avatar` (especially for Telegram groups).
     */
    fun resolveShortcutOrGatewayAvatar(
        context: Context,
        channel: RelayChannel,
        shortcutId: String,
        externalKey: String,
        displayName: String,
        contactId: Long,
    ): String? {
        if (contactId <= 0L) return null
        val appContext = context.applicationContext

        if (shortcutId.isNotBlank()) {
            val launcherApps = appContext.getSystemService(LauncherApps::class.java)
            if (launcherApps != null && launcherApps.hasShortcutHostPermission()) {
                val shortcuts = getShortcutsForPackage(launcherApps, channel.packageName)
                val tgId = if (channel == RelayChannel.TELEGRAM) extractTelegramChatId(shortcutId) else null
                val matched = shortcuts.firstOrNull { s ->
                    s.id.equals(shortcutId, ignoreCase = true) ||
                        (tgId != null && extractTelegramChatId(s.id) == tgId)
                }
                if (matched != null) {
                    val drawable = runCatching {
                        launcherApps.getShortcutIconDrawable(matched, DisplayMetrics.DENSITY_XXXHIGH)
                    }.getOrNull()
                    if (drawable != null) {
                        saveDrawableAvatar(appContext, contactId, drawable)?.let { return it }
                    }
                }
            }
        }

        val finalFile = File(avatarDir(appContext), "contact_$contactId.jpg")
        val jidQuery = externalKey.ifBlank { shortcutId }
        if (fetchGatewayAvatar(appContext, channel.code, jidQuery, displayName, finalFile)) {
            RelayStore.updateContactAvatarPath(appContext, contactId, finalFile.absolutePath)
            return finalFile.absolutePath
        }
        return null
    }

    /**
     * Background backfill:
     * 1. Refreshes Telegram contact/group avatars from DGX `/api/relay/avatar` once per session
     *    (replacing any accidental sender avatar on groups like Project BomDia with the real group photo!).
     * 2. Resolves any remaining missing avatars from Android `LauncherApps` shortcuts.
     */
    fun backfillShortcutAvatarsAsync(context: Context, forceGatewayRefresh: Boolean = false) {
        if (!backfillRunning.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        scope.launch {
            try {
                if (forceGatewayRefresh) {
                    gatewaySyncedContacts.clear()
                    gatewayMissAtMs.clear()
                }
                val launcherApps = appContext.getSystemService(LauncherApps::class.java)
                val canReadShortcuts = launcherApps != null && launcherApps.hasShortcutHostPermission()

                val contacts = RelayStore.contacts.value
                for (contact in contacts) {
                    // Step 1: Backfill missing externalKey from shortcuts if available
                    val matchedShortcutPair = if (canReadShortcuts) {
                        findShortcutForContact(launcherApps!!, contact)
                    } else {
                        null
                    }
                    if (matchedShortcutPair != null) {
                        val (identity, shortcut) = matchedShortcutPair
                        if (identity.externalKey.isBlank() && shortcut.id.isNotBlank()) {
                            val ext = when (identity.channel) {
                                RelayChannel.TELEGRAM -> extractTelegramChatId(shortcut.id)?.let { "tg:$it" } ?: shortcut.id
                                else -> shortcut.id
                            }
                            RelayStore.updateIdentityExternalKey(appContext, identity.id, ext)
                        }
                    }

                    // Step 2: Try authoritative DGX cached profile/group photo once per session
                    // (for Telegram always refresh once so groups get real group photo; for WA/SG when missing file)
                    val hasValidFileBeforeGateway = !contact.avatarPath.isNullOrBlank() && File(contact.avatarPath).isFile
                    val tgIdentity = contact.identities.firstOrNull { it.channel == RelayChannel.TELEGRAM }
                    val primaryGatewayIdentity = tgIdentity ?: contact.identities.firstOrNull {
                        it.channel == RelayChannel.WHATSAPP || it.channel == RelayChannel.SIGNAL
                    }
                    val shouldQueryGateway = primaryGatewayIdentity != null &&
                        (tgIdentity != null || !hasValidFileBeforeGateway) &&
                        gatewaySyncedContacts.add(contact.id)

                    if (shouldQueryGateway && primaryGatewayIdentity != null) {
                        val jidQuery = primaryGatewayIdentity.externalKey.ifBlank {
                            primaryGatewayIdentity.conversationKey.takeIf { !looksLikeBase64Hash(it) }.orEmpty()
                        }.ifBlank {
                            primaryGatewayIdentity.phoneOrHandle
                        }.ifBlank {
                            matchedShortcutPair?.second?.id?.let { sid ->
                                if (primaryGatewayIdentity.channel == RelayChannel.TELEGRAM) {
                                    extractTelegramChatId(sid)?.let { "tg:$it" } ?: sid
                                } else {
                                    sid
                                }
                            }.orEmpty()
                        }
                        val finalFile = File(avatarDir(appContext), "contact_${contact.id}.jpg")
                        if (fetchGatewayAvatar(
                                context = appContext,
                                channelCode = primaryGatewayIdentity.channel.code,
                                chatJid = jidQuery,
                                displayName = sanitizeDisplayName(contact.displayName),
                                targetFile = finalFile,
                            )
                        ) {
                            RelayStore.updateContactAvatarPath(appContext, contact.id, finalFile.absolutePath)
                            continue
                        }
                    }

                    // Step 3: If still missing an avatar file on disk, extract from LauncherApps shortcut
                    val hasValidFile = !contact.avatarPath.isNullOrBlank() && File(contact.avatarPath).isFile
                    if (!hasValidFile && matchedShortcutPair != null && launcherApps != null) {
                        val drawable = runCatching {
                            launcherApps.getShortcutIconDrawable(matchedShortcutPair.second, DisplayMetrics.DENSITY_XXXHIGH)
                        }.getOrNull()
                        if (drawable != null) {
                            saveDrawableAvatar(appContext, contact.id, drawable)
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                backfillRunning.set(false)
            }
        }
    }

    private fun findShortcutForContact(
        launcherApps: LauncherApps,
        contact: RelayContact,
    ): Pair<RelayIdentity, ShortcutInfo>? {
        val normContactName = contact.displayName.trim()
        for (identity in contact.identities) {
            val shortcuts = getShortcutsForPackage(launcherApps, identity.channel.packageName)
            if (shortcuts.isEmpty()) continue

            val extKey = identity.externalKey.trim()
            val tgId = if (identity.channel == RelayChannel.TELEGRAM) {
                extractTelegramChatId(extKey) ?: extractTelegramChatId(identity.conversationKey)
            } else {
                null
            }

            if (extKey.isNotBlank() || tgId != null) {
                val byId = shortcuts.firstOrNull { s ->
                    (extKey.isNotBlank() && s.id.equals(extKey, ignoreCase = true)) ||
                        (tgId != null && extractTelegramChatId(s.id) == tgId)
                }
                if (byId != null) return identity to byId
            }

            val normRawTitle = identity.rawTitle.trim()
            val byLabel = shortcuts.firstOrNull { s ->
                val shortL = s.shortLabel?.toString()?.trim().orEmpty()
                val longL = s.longLabel?.toString()?.trim().orEmpty()
                (normContactName.isNotEmpty() && (shortL.equals(normContactName, ignoreCase = true) || longL.equals(normContactName, ignoreCase = true))) ||
                    (normRawTitle.isNotEmpty() && (shortL.equals(normRawTitle, ignoreCase = true) || longL.equals(normRawTitle, ignoreCase = true)))
            }
            if (byLabel != null) return identity to byLabel
        }
        return null
    }

    private fun getShortcutsForPackage(
        launcherApps: LauncherApps,
        packageName: String,
    ): List<ShortcutInfo> {
        val now = System.currentTimeMillis()
        shortcutCache[packageName]?.let { cached ->
            if (now - cached.fetchedAtMs < SHORTCUT_CACHE_TTL_MS) return cached.list
        }
        val query = LauncherApps.ShortcutQuery().apply {
            setPackage(packageName)
            setQueryFlags(
                LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_CACHED or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED,
            )
        }
        val list = runCatching {
            launcherApps.getShortcuts(query, Process.myUserHandle()).orEmpty()
        }.getOrDefault(emptyList())
        shortcutCache[packageName] = CachedShortcuts(now, list)
        return list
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
