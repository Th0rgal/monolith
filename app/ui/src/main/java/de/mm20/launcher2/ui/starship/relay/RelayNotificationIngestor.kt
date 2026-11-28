package de.mm20.launcher2.ui.starship.relay

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.telephony.SmsManager
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.concurrent.ConcurrentHashMap

/**
 * Intercepts WhatsApp, Signal, Telegram, and SMS notifications for stealth reading
 * (zero read receipts) and caches RemoteInput / Mark-As-Read PendingIntents for instant replies.
 */
object RelayNotificationIngestor {
    private const val TAG = "RelayIngestor"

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

        val extras = notif.extras ?: return
        val rawTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
            ?: return
        if (rawTitle.isBlank()) return

        val conversationKey = sbn.tag?.takeIf { it.isNotBlank() } ?: rawTitle

        // Cache Reply (RemoteInput) and Mark-as-Read actions without triggering them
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
        // Extract full MessagingStyle if present, otherwise fallback to EXTRA_TEXT
        val messagingStyle = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notif)
        if (messagingStyle != null && messagingStyle.messages.isNotEmpty()) {
            for (m in messagingStyle.messages) {
                val text = m.text?.toString()?.trim().orEmpty()
                if (text.isBlank()) continue
                val sender = m.person?.name?.toString()?.trim().orEmpty().ifBlank { rawTitle }
                RelayStore.ingestIncomingMessage(
                    context = context,
                    channel = channel,
                    conversationKey = conversationKey,
                    rawTitle = rawTitle,
                    sender = sender,
                    body = text,
                    timestamp = if (m.timestamp > 0L) m.timestamp else sbn.postTime,
                )
                if (channel == RelayChannel.WHATSAPP &&
                    RelayAttachments.classify(channel = channel, text = text, hasNotificationImage = false).state.dbValue == "placeholder"
                ) {
                    hasWhatsappPlaceholder = true
                }
            }
        } else {
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
            if (text.isNotBlank()) {
                RelayStore.ingestIncomingMessage(
                    context = context,
                    channel = channel,
                    conversationKey = conversationKey,
                    rawTitle = rawTitle,
                    sender = rawTitle,
                    body = text,
                    timestamp = sbn.postTime,
                )
                if (channel == RelayChannel.WHATSAPP &&
                    RelayAttachments.classify(channel = channel, text = text, hasNotificationImage = false).state.dbValue == "placeholder"
                ) {
                    hasWhatsappPlaceholder = true
                }
            }
        }
        if (hasWhatsappPlaceholder) RelayMediaClient.syncPendingAsync(context)
        if (channel == RelayChannel.WHATSAPP) RelayTextSync.syncAsync(context)
    }

    fun hasQuickReply(channel: RelayChannel, conversationKey: String): Boolean {
        return actionCache[cacheKey(channel, conversationKey)]?.replyAction != null
    }

    fun sendReply(
        context: Context,
        contactId: Long,
        identity: RelayIdentity,
        text: String,
    ): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false

        // 1. Try cached RemoteInput first (zero app switch, instant)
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

        // 2. Cold-send fallback: SMS via SmsManager, or deep-link for WA/SG/TG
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
                    val uri = Uri.parse("https://wa.me/${Uri.encode(identity.phoneOrHandle)}?text=${Uri.encode(text)}")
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
