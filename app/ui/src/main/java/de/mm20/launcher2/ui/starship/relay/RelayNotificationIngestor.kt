package de.mm20.launcher2.ui.starship.relay

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.telephony.SmsManager
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Mirrors incoming WhatsApp, Signal, Telegram, and SMS notifications into [RelayStore],
 * caches their Reply / Mark-as-Read actions, and extracts contact avatars & identity keys.
 */
object RelayNotificationIngestor {
    private const val TAG = "RelayIngestor"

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

    private val avatarScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    data class CachedActions(
        val replyAction: Notification.Action? = null,
        val replyRemoteInput: RemoteInput? = null,
        val markAsReadIntent: PendingIntent? = null,
    )

    private val actionCache = ConcurrentHashMap<String, CachedActions>()

    private fun cacheKey(channel: RelayChannel, conversationKey: String) = "${channel.code}:$conversationKey"

    fun onNotificationPosted(context: Context, sbn: StatusBarNotification) {
        val channel = RelayChannel.fromPackage(sbn.packageName) ?: return
        val notif = sbn.notification ?: return
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val extras = notif.extras ?: return
        val rawTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
            ?: return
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
        val phoneOrHandle = resolvePhoneOrHandle(context, channel, shortcutId, rawTitle, messagingStyle)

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

        var hasWhatsappPlaceholder = false
        var resolvedContactId = -1L
        val hasExtraPicture = extras.containsKey(Notification.EXTRA_PICTURE)

        fun ingestMessage(sender: String, body: String, timestamp: Long, hasImg: Boolean) {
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
            )
            if (cid > 0L) resolvedContactId = cid
            if (channel == RelayChannel.WHATSAPP &&
                RelayAttachments.classify(channel, body, hasImg).state == RelayAttachments.State.PLACEHOLDER
            ) {
                hasWhatsappPlaceholder = true
            }
        }

        if (hasMessagingMessages) {
            for (m in messagingStyle!!.messages) {
                val text = m.text?.toString()?.trim().orEmpty()
                val msgHasImage = m.dataUri != null && m.dataMimeType?.startsWith("image/", ignoreCase = true) == true
                if (text.isBlank() && !msgHasImage) continue
                val sender = m.person?.name?.toString()?.trim().orEmpty().ifBlank { rawTitle }
                ingestMessage(
                    sender = sender,
                    body = text,
                    timestamp = if (m.timestamp > 0L) m.timestamp else sbn.postTime,
                    hasImg = msgHasImage,
                )
            }
        } else {
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
            if (text.isNotBlank() || hasExtraPicture) {
                ingestMessage(rawTitle, text, sbn.postTime, hasExtraPicture)
            }
        }

        // Persist contact avatar bitmap directly from notification (works even without Google Contacts photo)
        if (resolvedContactId > 0L) {
            extractNotificationAvatarBitmap(context, notif, messagingStyle)?.let { bmp ->
                val targetCid = resolvedContactId
                val appContext = context.applicationContext
                avatarScope.launch {
                    RelayAvatars.saveNotificationAvatar(appContext, targetCid, bmp)
                }
            }
        }

        if (hasWhatsappPlaceholder) RelayMediaClient.syncPendingAsync(context)
        when (channel) {
            RelayChannel.WHATSAPP, RelayChannel.TELEGRAM, RelayChannel.SIGNAL -> RelayTextSync.syncAsync(context)
            RelayChannel.SMS -> RelaySmsSync.syncAsync(context)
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
        // 1. Check shortcutId when it contains an actual phone JID (not @lid / tg id)
        if (shortcutId.isNotBlank()) {
            if (channel == RelayChannel.WHATSAPP && shortcutId.endsWith("@s.whatsapp.net", ignoreCase = true)) {
                val d = normalizePhoneDigits(shortcutId)
                if (d.length >= RELAY_MIN_MATCH_DIGITS) return d
            } else if (channel == RelayChannel.SMS || channel == RelayChannel.SIGNAL) {
                val d = normalizePhoneDigits(shortcutId)
                if (d.length >= RELAY_MIN_MATCH_DIGITS) return d
            }
        }

        // 2. Check MessagingStyle Person URI (tel:... or content://com.android.contacts/...)
        messagingStyle?.messages?.lastOrNull()?.person?.uri?.let { uriStr ->
            val resolved = RelayAvatars.resolvePhoneFromPersonUri(context, uriStr)
            if (resolved.length >= RELAY_MIN_MATCH_DIGITS) return resolved
        }

        // 3. Fallback: rawTitle if it is a bare phone number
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
    ): Bitmap? {
        return try {
            // 1. Prefer Notification.getLargeIcon() (WhatsApp/Telegram/SMS populate 144x144 contact photo here)
            notif.getLargeIcon()?.loadDrawable(context)?.let { drawableToBitmap(it) }?.let { return it }

            // 2. Fallback: MessagingStyle person icon (last incoming sender)
            val personIcon = messagingStyle?.messages?.lastOrNull { it.person?.icon != null }?.person?.icon
            personIcon?.toIcon(context)?.loadDrawable(context)?.let { drawableToBitmap(it) }
        } catch (_: Throwable) {
            null
        }
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap? {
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

    fun sendReply(
        context: Context,
        contactId: Long,
        identity: RelayIdentity,
        text: String,
    ): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false

        // Prefer cached RemoteInput reply
        val cached = actionCache[cacheKey(identity.channel, identity.conversationKey)]
        if (cached?.replyAction != null && cached.replyRemoteInput != null) {
            return try {
                val fillIn = Intent()
                val bundle = Bundle().apply {
                    putCharSequence(cached.replyRemoteInput.resultKey, clean)
                }
                RemoteInput.addResultsToIntent(arrayOf(cached.replyRemoteInput), fillIn, bundle)
                cached.replyAction.actionIntent.send(context, 0, fillIn)
                RelayStore.recordOutgoingMessage(context, contactId, identity.channel, identity.conversationKey, clean)
                true
            } catch (t: Throwable) {
                Log.w(TAG, "RemoteInput reply failed: ${t.message}")
                false
            }
        }

        // Fallback: SMS via SmsManager, or deep-link for messaging apps
        return sendColdFallback(context, contactId, identity, clean)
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
