package de.mm20.launcher2.ui.starship.relay

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telephony.SmsManager
import android.util.Log
import androidx.core.app.NotificationCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Mirrors incoming WhatsApp, Signal, Telegram, and SMS notifications into [RelayStore],
 * caches Reply / Mark-as-Read actions, extracts contact avatars (notification + ShortcutInfo),
 * and persists inline notification image previews locally.
 */
object RelayNotificationIngestor {
    private const val TAG = "RelayIngestor"
    private const val MEDIA_DIR = "relay_media"

    private val SYSTEM_NOISE_TITLES = setOf(
        "whatsapp",
        "telegram",
        "signal",
        "messages",
        "recent whatsapp messages",
        "whatsapp web",
    )

    private val SYSTEM_NOISE_BODY_REGEX = Regex(
        "^(?:" +
            "checking for new messages|" +
            "waiting for messages|" +
            "backup in progress|" +
            "\\d+\\s+new messages?(?:\\s+from\\s+\\d+\\s+chats?)?|" +
            "\\d+\\s+messages?\\s+from\\s+\\d+\\s+chats?|" +
            "\\d+\\s+nouveaux?\\s+messages?.*|" +
            "recherche de nouveaux messages.*|" +
            "sauvegarde en cours.*" +
            ")$",
        RegexOption.IGNORE_CASE,
    )

    // Strip WhatsApp unread count suffixes appended to group titles, e.g. "AeCP PPL 01/2026 (4 messages)"
    private val GROUP_COUNT_SUFFIX_REGEX = Regex(
        "\\s*\\(\\d+\\s+(?:new\\s+)?(?:messages?|nouveaux?\\s+messages?)\\)$",
        RegexOption.IGNORE_CASE,
    )

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    data class CachedActions(
        val replyAction: Notification.Action? = null,
        val replyRemoteInput: RemoteInput? = null,
        val markAsReadIntent: PendingIntent? = null,
    )

    private val actionCache = ConcurrentHashMap<String, CachedActions>()

    private fun cacheKey(channel: RelayChannel, conversationKey: String) = "${channel.code}:$conversationKey"

    private fun isCall(n: Notification) =
        n.category == Notification.CATEGORY_CALL || n.category == Notification.CATEGORY_MISSED_CALL

    @Suppress("DEPRECATION")
    private fun recordCall(context: Context, sbn: StatusBarNotification, channel: RelayChannel) {
        if (channel == RelayChannel.SMS) return
        val n = sbn.notification
        val extras = n.extras ?: return
        val person = extras.getParcelable<android.app.Person>(Notification.EXTRA_CALL_PERSON)
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        val titleIsStatus = RelayCalls.label(title, false, false, false) != null &&
            Regex("(?i)call|appel|chamada").containsMatchIn(title)
        val caller = sanitizeDisplayName(person?.name?.toString() ?: if (titleIsStatus) text else title)
        if (caller.isBlank() || caller.lowercase() in SYSTEM_NOISE_TITLES) return
        val label = RelayCalls.label(
            if (titleIsStatus) title else text,
            n.category == Notification.CATEGORY_MISSED_CALL,
            extras.getInt(Notification.EXTRA_CALL_TYPE) == Notification.CallStyle.CALL_TYPE_INCOMING,
            extras.getBoolean(Notification.EXTRA_CALL_IS_VIDEO),
        ) ?: return
        val shortcut = n.shortcutId.orEmpty()
        val external = resolveExternalKey(channel, shortcut)
        val phone = person?.uri?.let { RelayAvatars.resolvePhoneFromPersonUri(context, it) }
            .orEmpty().ifBlank { resolvePhoneOrHandle(context, channel, shortcut, caller, null) }
        RelayStore.recordCall(context, channel, caller, phone, external, label,
            n.`when`.takeIf { it in 1..sbn.postTime } ?: sbn.postTime)
    }

    fun onNotificationPosted(context: Context, sbn: StatusBarNotification) {
        val channel = RelayChannel.fromPackage(sbn.packageName) ?: return
        val notif = sbn.notification ?: return
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if (isCall(notif)) {
            ioScope.launch {
                runCatching { recordCall(context.applicationContext, sbn, channel) }
                    .onFailure { Log.w(TAG, "Failed to record call: ${it.javaClass.simpleName}") }
            }
            return
        }
        if ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val extras = notif.extras ?: return
        val rawTitleUnstripped = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
            ?: return
        val rawTitle = sanitizeDisplayName(GROUP_COUNT_SUFFIX_REGEX.replace(rawTitleUnstripped, ""))
        if (rawTitle.isBlank()) return

        val messagingStyle = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notif)
        val hasMessagingMessages = messagingStyle != null && messagingStyle.messages.isNotEmpty()

        // Skip generic app-status notifications ("WhatsApp", "Telegram", "Recent WhatsApp messages", etc.)
        if (!hasMessagingMessages) {
            val normTitle = rawTitle.lowercase()
            if (normTitle in SYSTEM_NOISE_TITLES || normTitle.startsWith("recent whatsapp")) return
            val fallbackBody = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
            if (fallbackBody.isBlank() || SYSTEM_NOISE_BODY_REGEX.matches(fallbackBody)) return
        }

        val conversationKey = sbn.tag?.takeIf { it.isNotBlank() } ?: rawTitle
        val shortcutId = notif.shortcutId?.trim().orEmpty()
        val externalKey = resolveExternalKey(channel, shortcutId)
        if (isWhatsAppStatus(channel, conversationKey) || isWhatsAppStatus(channel, externalKey)) return
        val phoneOrHandle = if (messagingStyle?.isGroupConversation == true || shortcutId.endsWith("@g.us")) ""
            else resolvePhoneOrHandle(context, channel, shortcutId, rawTitle, messagingStyle)

        // Cache Reply and Mark-as-Read actions
        var replyAct: Notification.Action? = null
        var replyInput: RemoteInput? = null
        var markReadPi: PendingIntent? = null
        notif.actions?.forEach { act ->
            val ri = act.remoteInputs?.firstOrNull()
            if (ri != null && replyAct == null) {
                replyAct = act
                replyInput = ri
            } else if (act.title?.toString()?.contains("read", ignoreCase = true) == true ||
                act.title?.toString()?.contains("lu", ignoreCase = true) == true
            ) {
                markReadPi = act.actionIntent
            }
        }
        if (replyAct != null || markReadPi != null) {
            actionCache[cacheKey(channel, conversationKey)] = CachedActions(replyAct, replyInput, markReadPi)
        }

        var hasMediaPlaceholder = false
        var resolvedContactId = -1L
        var latestSender = rawTitle
        var latestBody = ""
        var latestTs = 0L

        // Extract notification-level BigPicture bitmap if present
        val extraPictureSaved: Pair<String, String>? = extractExtraPicture(context, extras)?.let { bmp ->
            saveLocalBitmap(context, bmp)
        }

        fun ingestMessage(
            sender: String,
            body: String,
            timestamp: Long,
            localMedia: Pair<String, String>?,
        ) {
            val hasImg = localMedia != null
            val cid = RelayStore.ingestIncomingMessage(
                context = context,
                channel = channel,
                conversationKey = conversationKey,
                rawTitle = rawTitle,
                sender = sender,
                body = body,
                timestamp = timestamp,
                phoneOrHandle = phoneOrHandle,
                externalKey = externalKey,
                hasNotificationImage = hasImg,
                mediaPath = localMedia?.second,
                mediaSha256 = localMedia?.first,
            )
            if (cid > 0L) {
                resolvedContactId = cid
                if (timestamp >= latestTs) {
                    latestTs = timestamp
                    latestSender = sender
                    latestBody = body
                }
            }
            if (!hasImg && (channel == RelayChannel.WHATSAPP || channel == RelayChannel.TELEGRAM || channel == RelayChannel.SIGNAL) &&
                RelayAttachments.classify(channel, body, false).state == RelayAttachments.State.PLACEHOLDER
            ) {
                hasMediaPlaceholder = true
            }
        }

        if (messagingStyle != null && messagingStyle.messages.isNotEmpty()) {
            val lastIdx = messagingStyle.messages.lastIndex
            for ((idx, m) in messagingStyle.messages.withIndex()) {
                val text = m.text?.toString()?.trim().orEmpty()
                val msgMedia: Pair<String, String>? = m.dataUri?.let { uri ->
                    val mime = m.dataMimeType.orEmpty()
                    if (mime.isBlank() || mime.startsWith("image/", ignoreCase = true)) {
                        saveLocalImageUri(context, uri)
                    } else {
                        null
                    }
                } ?: if (idx == lastIdx) extraPictureSaved else null

                if (text.isBlank() && msgMedia == null) continue
                val sender = sanitizeDisplayName(m.person?.name?.toString().orEmpty()).ifBlank { rawTitle }
                ingestMessage(
                    sender = sender,
                    body = text,
                    timestamp = if (m.timestamp > 0L) m.timestamp else sbn.postTime,
                    localMedia = msgMedia,
                )
            }
        } else {
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
            if (text.isNotBlank() || extraPictureSaved != null) {
                ingestMessage(rawTitle, text, sbn.postTime, extraPictureSaved)
            }
        }

        // Persist contact/group avatar properly:
        // - For group chats, NEVER use a member's person.icon as the group avatar!
        //   Save each member's person.icon under sender_<hash>.jpg, and resolve the group's own
        //   photo from notif.largeIcon, ShortcutInfo, or DGX /api/relay/avatar.
        val isGroupChat = messagingStyle?.isGroupConversation == true ||
            extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) != null ||
            shortcutId.endsWith("@g.us", ignoreCase = true)

        if (messagingStyle != null && messagingStyle.messages.isNotEmpty()) {
            val seenSenders = HashSet<String>()
            for (m in messagingStyle.messages) {
                val pName = m.person?.name?.toString()?.trim().orEmpty()
                val pIcon = m.person?.icon
                if (pName.length >= 2 && pIcon != null && seenSenders.add(pName.lowercase())) {
                    val appContext = context.applicationContext
                    ioScope.launch {
                        runCatching {
                            pIcon.toIcon(appContext).loadDrawable(appContext)?.let { d ->
                                RelayAvatars.saveSenderAvatar(appContext, pName, d)
                            }
                        }
                    }
                }
            }
        }

        var notifBmpForPoster: Bitmap? = null
        val postTs = if (latestTs > 0L) latestTs else sbn.postTime
        if (resolvedContactId > 0L) {
            val targetCid = resolvedContactId
            val appContext = context.applicationContext
            val notifBmp = extractNotificationAvatarBitmap(context, notif, messagingStyle, isGroupChat)
            notifBmpForPoster = notifBmp?.let {
                runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
            }
            ioScope.launch {
                if (notifBmp != null) {
                    RelayAvatars.saveNotificationAvatar(appContext, targetCid, notifBmp)
                    if (!notifBmp.isRecycled) notifBmp.recycle()
                } else {
                    val resolvedPath = RelayAvatars.resolveShortcutOrGatewayAvatar(
                        context = appContext,
                        channel = channel,
                        shortcutId = shortcutId,
                        externalKey = externalKey,
                        displayName = rawTitle,
                        contactId = targetCid,
                    )
                    if (resolvedPath != null && latestBody.isNotBlank()) {
                        RelayNotificationPoster.notifyIncomingMessage(
                            context = appContext,
                            contactId = targetCid,
                            channel = channel,
                            contactTitle = rawTitle,
                            sender = latestSender,
                            body = latestBody,
                            timestamp = postTs,
                            silentRefresh = true,
                        )
                    }
                }
            }
        }

        if (resolvedContactId > 0L && latestBody.isNotBlank()) {
            val posted = RelayNotificationPoster.notifyIncomingMessage(
                context = context,
                contactId = resolvedContactId,
                channel = channel,
                contactTitle = rawTitle,
                sender = latestSender,
                body = latestBody,
                timestamp = postTs,
                avatarBitmapOverride = notifBmpForPoster,
            )
            if (notifBmpForPoster != null && !notifBmpForPoster.isRecycled) {
                notifBmpForPoster.recycle()
            }
            // Only hide the source copy when Relay actually posts its own notification.
            if (posted &&
                RelayNotificationPoster.isSuppressSourceEnabled(context)
            ) {
                runCatching {
                    de.mm20.launcher2.notifications.NotificationService.cancelNotificationByKey(sbn.key)
                }
            }
        }

        if (hasMediaPlaceholder) RelayMediaClient.syncPendingAsync(context)
        when (channel) {
            RelayChannel.WHATSAPP, RelayChannel.TELEGRAM, RelayChannel.SIGNAL -> RelayTextSync.syncAsync(context)
            RelayChannel.SMS -> RelaySmsSync.syncAsync(context)
        }
    }

    /**
     * Synchronizes remote read state when the source messaging app itself dismisses its notification
     * (`REASON_APP_CANCEL` / `REASON_APP_CANCEL_ALL` — i.e., user read the chat directly in Telegram,
     * WhatsApp, Signal, or SMS, or read it on another synced device). User swipes (`REASON_CANCEL`)
     * are intentionally ignored to preserve stealth-read tracking.
     */
    fun onNotificationRemoved(context: Context, sbn: StatusBarNotification, reason: Int) {
        val channel = RelayChannel.fromPackage(sbn.packageName) ?: return
        val notif = sbn.notification ?: return
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        if (isCall(notif)) return
        val extras = notif.extras
        val rawTitleUnstripped = extras?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()
            ?: extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
            ?: ""
        val rawTitle = GROUP_COUNT_SUFFIX_REGEX.replace(rawTitleUnstripped, "").trim()
        val conversationKey = sbn.tag?.takeIf { it.isNotBlank() } ?: rawTitle
        val shortcutId = notif.shortcutId?.trim().orEmpty()
        val externalKey = resolveExternalKey(channel, shortcutId)
        if (isWhatsAppStatus(channel, conversationKey) || isWhatsAppStatus(channel, externalKey)) return

        if (conversationKey.isNotBlank()) {
            actionCache.remove(cacheKey(channel, conversationKey))
        }

        val appCancelled = reason == NotificationListenerService.REASON_APP_CANCEL ||
            reason == NotificationListenerService.REASON_APP_CANCEL_ALL
        if (!appCancelled) return

        RelayStore.markReadRemotelyByIdentity(
            context = context,
            channel = channel,
            conversationKey = conversationKey,
            externalKey = externalKey,
            rawTitle = rawTitle,
            // A delayed removal must not clear messages from a newer notification.
            upToTimestampMs = sbn.postTime,
        )
    }

    @Suppress("DEPRECATION")
    private fun extractExtraPicture(context: Context, extras: Bundle): Bitmap? {
        return try {
            val bmp = extras.getParcelable<Bitmap>(Notification.EXTRA_PICTURE)
            if (bmp != null && !bmp.isRecycled) return bmp
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val icon = extras.getParcelable<Icon>(Notification.EXTRA_PICTURE_ICON)
                icon?.loadDrawable(context)?.let { RelayAvatars.drawableToBitmap(it) }
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    /** Copies an ephemeral notification image content URI into app-private storage, returning (sha256, path). */
    private fun saveLocalImageUri(context: Context, uri: Uri): Pair<String, String>? {
        return try {
            val targetDir = File(context.applicationContext.filesDir, MEDIA_DIR)
            if (!targetDir.exists()) targetDir.mkdirs()
            val stored = context.applicationContext.contentResolver.openInputStream(uri)?.use { input ->
                RelayMediaClient.writeAndVerifyAtomic(input, targetDir, expectedSha256 = null)
            } ?: return null
            stored.first to stored.second.absolutePath
        } catch (t: Throwable) {
            Log.d(TAG, "image uri copy failed: ${t.javaClass.simpleName}")
            null
        }
    }

    private fun saveLocalBitmap(context: Context, bitmap: Bitmap): Pair<String, String>? {
        return try {
            val baos = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, baos)
            val bytes = baos.toByteArray()
            if (bytes.isEmpty()) return null
            val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
            val targetDir = File(context.applicationContext.filesDir, MEDIA_DIR)
            if (!targetDir.exists()) targetDir.mkdirs()
            val finalFile = File(targetDir, "$sha.jpg")
            if (!finalFile.isFile || finalFile.length() == 0L) {
                val tmp = File(targetDir, ".tmp_${System.nanoTime()}.jpg")
                FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
                if (!tmp.renameTo(finalFile)) {
                    finalFile.delete()
                    tmp.renameTo(finalFile)
                }
            }
            sha to finalFile.absolutePath
        } catch (_: Throwable) {
            null
        }
    }

    private fun resolveExternalKey(channel: RelayChannel, shortcutId: String): String {
        if (shortcutId.isBlank()) return ""
        return when (channel) {
            RelayChannel.WHATSAPP -> shortcutId
            RelayChannel.TELEGRAM -> extractTelegramChatId(shortcutId)?.let { "tg:$it" } ?: shortcutId
            RelayChannel.SIGNAL -> shortcutId
            RelayChannel.SMS -> normalizePhoneDigits(shortcutId).ifBlank { shortcutId }
        }
    }

    private fun resolvePhoneOrHandle(
        context: Context,
        channel: RelayChannel,
        shortcutId: String,
        rawTitle: String,
        messagingStyle: NotificationCompat.MessagingStyle?,
    ): String {
        if (shortcutId.isNotBlank()) {
            if (channel == RelayChannel.WHATSAPP && shortcutId.endsWith("@s.whatsapp.net", ignoreCase = true)) {
                val d = normalizePhoneDigits(shortcutId)
                if (d.length >= RELAY_MIN_MATCH_DIGITS) return d
            } else if (channel == RelayChannel.SMS || (channel == RelayChannel.SIGNAL && shortcutId.startsWith("+"))) {
                val d = normalizePhoneDigits(shortcutId)
                if (d.length >= RELAY_MIN_MATCH_DIGITS) return d
            }
        }

        messagingStyle?.messages?.lastOrNull()?.person?.uri?.let { uriStr ->
            val resolved = RelayAvatars.resolvePhoneFromPersonUri(context, uriStr)
            if (resolved.length >= RELAY_MIN_MATCH_DIGITS) return resolved
        }

        if (RelayStore.isBarePhoneNumber(rawTitle)) {
            val d = normalizePhoneDigits(rawTitle)
            if (d.length >= RELAY_MIN_MATCH_DIGITS) return d
        }
        return ""
    }

    private fun extractNotificationAvatarBitmap(
        context: Context,
        notif: Notification,
        messagingStyle: NotificationCompat.MessagingStyle?,
        isGroupChat: Boolean,
    ): Bitmap? {
        return try {
            notif.getLargeIcon()?.loadDrawable(context)?.let { RelayAvatars.drawableToBitmap(it) }?.let { return it }
            // Only fall back to sender person.icon for 1-to-1 DMs — never overwrite a group's photo with a member's face.
            if (isGroupChat) return null
            val personIcon = messagingStyle?.messages?.lastOrNull { it.person?.icon != null }?.person?.icon
            personIcon?.toIcon(context)?.loadDrawable(context)?.let { RelayAvatars.drawableToBitmap(it) }
        } catch (_: Throwable) {
            null
        }
    }

    fun sendReply(
        context: Context,
        contactId: Long,
        identity: RelayIdentity,
        text: String,
    ): Boolean {
        val (ok, _) = sendReplyBlocking(context, contactId, identity, text)
        return ok
    }

    /** Prefer a receipt from the gateway or Android. Keep inline replies for notification-only chats. */
    fun sendReplyBlocking(
        context: Context,
        contactId: Long,
        identity: RelayIdentity,
        text: String,
        replyToSender: String = "",
        replyToText: String = "",
        pendingId: Long? = null,
        startedAt: Long = System.currentTimeMillis(),
        mentions: List<RelayTag> = emptyList(),
        clientId: String = "",
    ): Pair<Boolean, String?> {
        val clean = text.trim()
        if (clean.isEmpty()) return false to "Empty message"

        // A local write failure after dispatch must never trigger a second send.
        fun recordAccepted(gatewayId: String = "") {
            try {
                RelayStore.recordOutgoingMessage(
                    context = context,
                    contactId = contactId,
                    channel = identity.channel,
                    conversationKey = identity.conversationKey,
                    gatewayId = gatewayId,
                    pendingId = pendingId,
                    now = startedAt,
                    newSmsRoute = identity.takeIf { it.channel == RelayChannel.SMS && it.id < 0 },
                    body = clean,
                    replyToSender = replyToSender,
                    replyToText = replyToText,
                )
            } catch (e: Exception) {
                if (pendingId != null) throw e
                Log.w(TAG, "Local send history update failed: ${e.javaClass.simpleName}")
            }
        }

        val cached = if (mentions.isNotEmpty() || identity.channel == RelayChannel.SMS || identity.id < 0 ||
            replyToText.isNotBlank() || (identity.externalKey.isNotBlank() && RelayGateway.loadConfig(context) != null)
        ) null else actionCache[cacheKey(identity.channel, identity.conversationKey)]
        if (cached?.replyAction != null && cached.replyRemoteInput != null) {
            try {
                val fillIn = Intent()
                val bundle = Bundle().apply {
                    putCharSequence(cached.replyRemoteInput.resultKey, clean)
                }
                RemoteInput.addResultsToIntent(arrayOf(cached.replyRemoteInput), fillIn, bundle)
                cached.replyAction.actionIntent.send(context, 0, fillIn)
                // Android accepted the intent, but only a sync echo can confirm the send.
                if (pendingId != null) {
                    RelayStore.transitionSend(context, pendingId, RelayAttachments.State.UNCONFIRMED)
                    return true to null
                }
                recordAccepted()
                return true to null
            } catch (t: PendingIntent.CanceledException) {
                Log.w(TAG, "RemoteInput reply failed, falling through to gateway: ${t.message}")
            }
        }

        if (identity.channel == RelayChannel.SMS) {
            return try {
                val phone = identity.phoneOrHandle.ifBlank { identity.rawTitle }
                val failure = sendRelaySms(context.applicationContext, phone, clean)
                if (failure != null) return false to failure
                recordAccepted()
                runCatching { RelaySmsSync.syncAsync(context) }
                true to null
            } catch (t: Throwable) {
                Log.w(TAG, "SMS send failed: ${t.message}")
                false to when (t) {
                    is SecurityException -> "SMS permission missing. Allow Relay to send SMS."
                    is IllegalArgumentException -> "Invalid SMS number or text."
                    else -> "SMS unconfirmed. Check Messages before retrying."
                }
            }
        }

        val chatJid = identity.externalKey.ifBlank { identity.conversationKey }
        val res = RelayBridgeClient.sendMessageBlocking(
            context = context,
            channelCode = identity.channel.code,
            chatJid = chatJid,
            phoneOrHandle = identity.phoneOrHandle,
            rawTitle = identity.rawTitle,
            text = clean,
            mentions = mentions,
            clientId = clientId,
            replyToSender = replyToSender,
            replyToText = replyToText,
        )
        return if (res.ok) {
            recordAccepted(res.msgId.takeIf { it.isNotBlank() }?.let { "${identity.channel.code.lowercase()}:out:$it" }.orEmpty())
            true to null
        } else {
            val err = res.error.ifBlank { "Failed to send via ${identity.channel.label}" }
            Log.w(TAG, "Gateway send failed (${identity.channel.code}): $err")
            false to err
        }
    }

    fun sendMarkAsRead(context: Context, contact: RelayContact): Boolean {
        var anySent = false
        for (id in contact.identities) {
            val pi = actionCache[cacheKey(id.channel, id.conversationKey)]?.markAsReadIntent
            if (pi != null) {
                try {
                    pi.send()
                    anySent = true
                } catch (t: Throwable) {
                    Log.w(TAG, "MarkAsRead failed for ${id.channel}: ${t.message}")
                }
            }
        }
        RelayStore.markReadReceiptSent(context, contact.id)
        return anySent
    }

    private fun sendColdFallback(
        context: Context,
        contactId: Long,
        identity: RelayIdentity,
        text: String,
    ): Boolean {
        return try {
            when (identity.channel) {
                RelayChannel.SMS -> {
                    val phone = identity.phoneOrHandle.ifBlank { identity.rawTitle }
                    @Suppress("DEPRECATION")
                    SmsManager.getDefault().sendTextMessage(phone, null, text, null, null)
                    RelayStore.recordOutgoingMessage(context, contactId, identity.channel, identity.conversationKey, text)
                    true
                }
                RelayChannel.WHATSAPP -> {
                    val phone = identity.phoneOrHandle.ifBlank {
                        if (identity.externalKey.endsWith("@s.whatsapp.net", ignoreCase = true)) {
                            normalizePhoneDigits(identity.externalKey)
                        } else {
                            ""
                        }
                    }
                    val uri = Uri.parse("https://wa.me/${Uri.encode(phone)}?text=${Uri.encode(text)}")
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                }
                RelayChannel.SIGNAL -> {
                    val intent = context.packageManager.getLaunchIntentForPackage(RelayChannel.SIGNAL.packageName)
                        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (intent != null) context.startActivity(intent)
                    intent != null
                }
                RelayChannel.TELEGRAM -> {
                    val uri = if (identity.phoneOrHandle.isNotBlank()) {
                        Uri.parse("tg://resolve?domain=${Uri.encode(identity.phoneOrHandle)}")
                    } else {
                        Uri.parse("tg://")
                    }
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Cold send fallback failed: ${t.message}")
            false
        }
    }
}
