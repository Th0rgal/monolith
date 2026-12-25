package de.mm20.launcher2.ui.starship.relay

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.QuoteSpan
import android.text.style.RelativeSizeSpan
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.FileProvider
import androidx.core.content.LocusIdCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import de.mm20.launcher2.ui.R
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Emits unified, stealth-read-safe Relay notifications grouped by [RelayContact.id]
 * with inline Reply (`RemoteInput`), explicit `VU ✓` Mark-as-Read, and direct thread jump.
 */
object RelayNotificationPoster {
    private const val TAG = "RelayNotifPoster"
    private const val PREFS_NAME = "relay_notifications"
    private const val KEY_ENABLED = "relay_notif_enabled"
    private const val KEY_FAVORITES_ONLY = "relay_notif_favorites_only"
    private const val KEY_SUPPRESS_SOURCE = "relay_suppress_source_notifs"
    const val CHANNEL_ID = "relay_messages"
    const val GROUP_KEY = "de.mm20.launcher2.relay.MESSAGES"
    const val EXTRA_CONTACT_ID = "relay_contact_id"
    const val EXTRA_CHANNEL_CODE = "relay_channel_code"
    const val ACTION_REPLY = "de.mm20.launcher2.relay.ACTION_REPLY"
    const val ACTION_MARK_READ = "de.mm20.launcher2.relay.ACTION_MARK_READ"
    const val REMOTE_INPUT_KEY = "relay_reply_text"

    private const val NOTIF_ID_SUMMARY = 83999
    private const val NOTIF_ID_BASE = 84000
    private val avatarScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastPostedTsByContact = ConcurrentHashMap<Long, Long>()

    @Volatile
    var activeVisibleContactId: Long? = null

    fun isEnabled(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    fun isFavoritesOnlyEnabled(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_FAVORITES_ONLY, true)

    fun setFavoritesOnlyEnabled(context: Context, favoritesOnly: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_FAVORITES_ONLY, favoritesOnly)
            .apply()
    }

    fun isSuppressSourceEnabled(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            // Default on: Relay is the single inbox, so the source app's copy of the same
            // message would only be a duplicate alert. Still toggleable in Relay settings.
            .getBoolean(KEY_SUPPRESS_SOURCE, true)

    fun setSuppressSourceEnabled(context: Context, suppress: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SUPPRESS_SOURCE, suppress)
            .apply()
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Relay Messages",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Unified notifications for Signal, WhatsApp, Telegram, and SMS in Relay"
            setShowBadge(true)
            enableVibration(true)
        }
        nm.createNotificationChannel(channel)
    }

    fun notificationIdFor(contactId: Long): Int = NOTIF_ID_BASE + ((contactId and 0x7FFF).toInt())

    fun shortcutIdFor(contactId: Long): String = "relay_conv_$contactId"

    private fun smallIconResFor(channel: RelayChannel): Int = when (channel) {
        RelayChannel.TELEGRAM -> R.drawable.ic_relay_notif_telegram
        RelayChannel.WHATSAPP -> R.drawable.ic_relay_notif_whatsapp
        RelayChannel.SIGNAL -> R.drawable.ic_relay_notif_signal
        RelayChannel.SMS -> R.drawable.ic_relay_notif_sms
    }

    private fun accentColorFor(channel: RelayChannel): Int = when (channel) {
        RelayChannel.TELEGRAM -> 0xFF229ED9.toInt()
        RelayChannel.WHATSAPP -> 0xFF25D366.toInt()
        RelayChannel.SIGNAL -> 0xFF3A76F0.toInt()
        RelayChannel.SMS -> 0xFFE5A93B.toInt()
    }

    private fun renderMonogramBitmap(displayName: String, sizePx: Int = 192): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val (initial, background) = notificationMonogram(displayName)
        canvas.drawColor(background)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = sizePx * if (initial.length > 1) 0.43f else 0.54f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
            val width = measureText(initial)
            if (width > sizePx * 0.74f) textSize *= sizePx * 0.74f / width
        }
        val fm = textPaint.fontMetrics
        val baseline = (sizePx / 2f) - ((fm.ascent + fm.descent) / 2f)
        canvas.drawText(initial, sizePx / 2f, baseline, textPaint)
        return bmp
    }

    private fun centerCropSquare(src: Bitmap, targetPx: Int = 192): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0) return src
        val side = minOf(w, h)
        val x = (w - side) / 2
        val y = (h - side) / 2
        val cropped = if (w != h) Bitmap.createBitmap(src, x, y, side, side) else src
        val scaled = if (side != targetPx) {
            Bitmap.createScaledBitmap(cropped, targetPx, targetPx, true)
        } else {
            cropped.copy(Bitmap.Config.ARGB_8888, false)
        }
        if (cropped !== src && cropped !== scaled && !cropped.isRecycled) {
            cropped.recycle()
        }
        return scaled
    }

    private fun decodeAvatarBitmap(context: Context, contact: RelayContact?, overrideBmp: Bitmap?): Bitmap? {
        if (overrideBmp != null && !overrideBmp.isRecycled && overrideBmp.width > 0 && overrideBmp.height > 0) {
            return runCatching { centerCropSquare(overrideBmp) }.getOrNull()
        }
        val path = contact?.avatarPath?.takeIf { it.isNotBlank() }
            ?: contact?.let { File(context.filesDir, "relay_avatars/contact_${it.id}.jpg").absolutePath }
        if (path != null) {
            val f = File(path)
            if (f.isFile && f.length() > 0L) {
                val bmp = runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
                if (bmp != null) {
                    val sq = runCatching { centerCropSquare(bmp) }.getOrNull()
                    if (sq != null && sq !== bmp && !bmp.isRecycled) bmp.recycle()
                    if (sq != null) return sq
                }
            }
        }
        if (contact != null) {
            val uri = RelayAvatars.peekCachedForContact(contact)
            if (uri != null) {
                val bmp = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                }.getOrNull()
                if (bmp != null) {
                    val sq = runCatching { centerCropSquare(bmp) }.getOrNull()
                    if (sq != null && sq !== bmp && !bmp.isRecycled) bmp.recycle()
                    if (sq != null) return sq
                }
            }
        }
        return null
    }

    private fun decodeSenderAvatarIcon(
        context: Context,
        senderName: String,
        allContacts: List<RelayContact>,
        fallbackIcon: IconCompat?,
    ): IconCompat? {
        val f = RelayAvatars.peekSenderAvatarFile(context, senderName, allContacts)
        if (f != null && f.isFile && f.length() > 0L) {
            val bmp = runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
            if (bmp != null) {
                val sq = runCatching { centerCropSquare(bmp) }.getOrNull()
                if (sq != null && sq !== bmp && !bmp.isRecycled) bmp.recycle()
                if (sq != null) return IconCompat.createWithBitmap(sq)
            }
        }
        return fallbackIcon
    }

    private fun contentUriForNotificationImage(context: Context, mediaPath: String?): Pair<String, Uri>? {
        val path = mediaPath?.trim().orEmpty()
        if (path.isEmpty()) return null
        val src = File(path)
        if (!src.isFile || src.length() <= 0L) return null
        // RelayMediaClient stores verified attachments under extensionless SHA-256 names.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(path, bounds) }.getOrNull()
        val mime = bounds.outMimeType?.takeIf { it.startsWith("image/") } ?: return null
        val authority = "${context.packageName}.fileprovider"
        val uri = runCatching {
            FileProvider.getUriForFile(context, authority, src)
        }.getOrElse {
            // Fallback: mirror into cacheDir (always exposed by GenericFileProvider)
            runCatching {
                val previewDir = File(context.cacheDir, "relay_notif_previews").apply { mkdirs() }
                val dst = File(previewDir, src.name)
                if (!dst.isFile || dst.length() != src.length()) {
                    src.copyTo(dst, overwrite = true)
                }
                FileProvider.getUriForFile(context, authority, dst)
            }.getOrNull()
        } ?: return null
        runCatching {
            context.grantUriPermission(
                "com.android.systemui",
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        return mime to uri
    }

    private fun formatNotificationBody(m: RelayMessage, accentColor: Int): CharSequence {
        if (m.ephemeral == RelayAttachments.Ephemeral.VIEW_ONCE) {
            return "🔒 View-once photo"
        }
        val raw = photoPreview(m.body).trim()
        val base = when {
            raw.isNotEmpty() && !raw.equals("null", ignoreCase = true) && !raw.equals("none", ignoreCase = true) -> raw
            m.kind == RelayAttachments.Kind.IMAGE -> "Photo"
            m.kind == RelayAttachments.Kind.VIDEO -> "🎬 Video"
            m.kind == RelayAttachments.Kind.AUDIO -> "🎤 Voice message"
            m.kind == RelayAttachments.Kind.DOCUMENT -> "📄 Document"
            else -> "New message"
        }
        val quote = m.replyToText?.let(::photoPreview)?.replace('\n', ' ')?.trim().orEmpty()
        if (quote.isEmpty()) return base
        val clipped = if (quote.length > 48) quote.take(47) + "…" else quote
        return SpannableStringBuilder().apply {
            val qStart = length
            append(clipped)
            val qEnd = length
            val quoteSpan = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                QuoteSpan(accentColor, 6, 16)
            } else {
                QuoteSpan(accentColor)
            }
            setSpan(quoteSpan, qStart, qEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(RelativeSizeSpan(0.86f), qStart, qEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(0xFF9AA0A6.toInt()), qStart, qEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append('\n')
            append(base)
        }
    }

    private fun updateGroupSummary(context: Context, nm: NotificationManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val activeRelay = runCatching {
            nm.activeNotifications.filter {
                it.id >= NOTIF_ID_BASE && it.id != NOTIF_ID_SUMMARY && it.notification.group == GROUP_KEY
            }
        }.getOrDefault(emptyList())
        if (activeRelay.size < 2) {
            nm.cancel(NOTIF_ID_SUMMARY)
            return
        }
        val openInbox = Intent(context, RelayInboxActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openInboxPi = PendingIntent.getActivity(
            context,
            NOTIF_ID_SUMMARY,
            openInbox,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val summary = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_relay_notif_signal)
            .setContentTitle("Relay")
            .setContentText("${activeRelay.size} conversations")
            .setGroup(GROUP_KEY)
            .setGroupSummary(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(openInboxPi)
            .build()
        nm.notify(NOTIF_ID_SUMMARY, summary)
    }

    fun cancelForContact(context: Context, contactId: Long) {
        val nm = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return
        nm.cancel(notificationIdFor(contactId))
        updateGroupSummary(context.applicationContext, nm)
    }

    /** Silently refreshes an already-visible notification (e.g. once an image finishes downloading). */
    fun refreshIfActive(context: Context, contactId: Long) {
        val appContext = context.applicationContext
        if (contactId <= 0L || !isEnabled(appContext) || activeVisibleContactId == contactId) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        val targetId = notificationIdFor(contactId)
        val isActive = runCatching { nm.activeNotifications.any { it.id == targetId } }.getOrDefault(false)
        if (!isActive) return
        val contact = RelayStore.contacts.value.firstOrNull { it.id == contactId } ?: return
        val latest = RelayStore.getMessagesForContact(appContext, contactId)
            .lastOrNull { !it.isOutgoing && !it.isReadLocally }
            ?: return
        notifyIncomingMessage(
            context = appContext,
            contactId = contactId,
            channel = latest.channel,
            contactTitle = contact.displayName,
            sender = latest.sender.ifBlank { contact.displayName },
            body = formatNotificationBody(latest, accentColorFor(latest.channel)).toString(),
            timestamp = latest.timestamp,
            silentRefresh = true,
        )
    }

    fun notifyIncomingMessage(
        context: Context,
        contactId: Long,
        channel: RelayChannel,
        contactTitle: String,
        sender: String,
        body: String,
        timestamp: Long,
        avatarBitmapOverride: Bitmap? = null,
        silentRefresh: Boolean = false,
    ): Boolean {
        val appContext = context.applicationContext
        if (contactId <= 0L) return false
        if (!isEnabled(appContext)) return false
        if (activeVisibleContactId == contactId) return false
        val cleanBody = body.trim()
        if (cleanBody.isEmpty() || cleanBody.equals("null", ignoreCase = true) || cleanBody.equals("none", ignoreCase = true)) {
            return false
        }
        // Debounce duplicate NotificationPosted bursts for the same timestamp (unless refreshing avatar silently)
        val prevTs = lastPostedTsByContact[contactId] ?: 0L
        if (!silentRefresh && timestamp <= prevTs && timestamp > 0L) return false
        if (timestamp > prevTs) {
            lastPostedTsByContact[contactId] = timestamp
        }

        try {
            ensureChannel(appContext)
            val nm = appContext.getSystemService(NotificationManager::class.java) ?: return false

            if (!nm.areNotificationsEnabled() || nm.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) return false
            val allContacts = RelayStore.contacts.value
            val contact = allContacts.firstOrNull { it.id == contactId }
            if (channel != RelayChannel.SMS && isFavoritesOnlyEnabled(appContext) && contact?.isPinned != true) return false
            val displayName = contact?.displayName?.takeIf { it.isNotBlank() } ?: contactTitle.ifBlank { sender }
            val resolvedAvatar = decodeAvatarBitmap(appContext, contact, avatarBitmapOverride)
            val avatarBmp = resolvedAvatar
                ?: renderMonogramBitmap(displayName)
            val avatarIcon = IconCompat.createWithBitmap(avatarBmp)

            val shortcutId = shortcutIdFor(contactId)
            val isGroup = sender.isNotBlank() && !sender.equals(displayName, ignoreCase = true)

            val conversationPerson = Person.Builder()
                .setKey(shortcutId)
                .setName(displayName)
                .setIcon(avatarIcon)
                .build()

            val openIntent = Intent(appContext, RelayInboxActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_CONTACT_ID, contactId)
            }

            // Publish a long-lived dynamic Conversation Shortcut (just like Telegram) so Android 15
            // renders the full circular profile picture + colored channel logo badge in Conversations.
            runCatching {
                val shortcut = ShortcutInfoCompat.Builder(appContext, shortcutId)
                    .setShortLabel(displayName)
                    .setLongLived(true)
                    .setIntent(openIntent)
                    .setPerson(conversationPerson)
                    .setLocusId(LocusIdCompat(shortcutId))
                    .setIcon(avatarIcon)
                    .build()
                ShortcutManagerCompat.pushDynamicShortcut(appContext, shortcut)
            }

            val me = Person.Builder().setKey("relay_me").setName("Thomas").build()
            val senderLabel = if (isGroup) sender else displayName
            val primarySenderIcon = if (isGroup) {
                decodeSenderAvatarIcon(appContext, sender, allContacts, avatarIcon)
            } else {
                avatarIcon
            }
            val senderPerson = Person.Builder()
                .setKey(if (isGroup) "relay_sender_${sender.lowercase()}" else shortcutId)
                .setName(senderLabel)
                .apply { if (primarySenderIcon != null) setIcon(primarySenderIcon) }
                .build()

            val style = NotificationCompat.MessagingStyle(me)
                .setGroupConversation(isGroup)
            if (isGroup) {
                style.setConversationTitle(displayName)
            }

            // Include up to the last 4 unread messages in this thread for rich context (with inline image previews!)
            val recentUnread = RelayStore.getMessagesForContact(appContext, contactId)
                .filter { !it.isOutgoing && !it.isReadLocally }
                .takeLast(4)

            if (recentUnread.isNotEmpty()) {
                for (m in recentUnread) {
                    val mSender = m.sender.ifBlank { displayName }
                    val mIcon = if (isGroup) {
                        decodeSenderAvatarIcon(appContext, mSender, allContacts, avatarIcon)
                    } else {
                        avatarIcon
                    }
                    val p = Person.Builder()
                        .setKey(if (isGroup) "relay_sender_${mSender.lowercase()}" else shortcutId)
                        .setName(mSender)
                        .apply { if (mIcon != null) setIcon(mIcon) }
                        .build()
                    val msgObj = NotificationCompat.MessagingStyle.Message(
                        formatNotificationBody(m, accentColorFor(m.channel)),
                        m.timestamp,
                        p,
                    )
                    if (m.kind == RelayAttachments.Kind.IMAGE && m.ephemeral != RelayAttachments.Ephemeral.VIEW_ONCE) {
                        val mediaData = contentUriForNotificationImage(appContext, m.mediaPath)
                        if (mediaData != null) {
                            msgObj.setData(mediaData.first, mediaData.second)
                        }
                    }
                    style.addMessage(msgObj)
                }
            } else {
                style.addMessage(cleanBody, if (timestamp > 0L) timestamp else System.currentTimeMillis(), senderPerson)
            }

            val openPi = PendingIntent.getActivity(
                appContext,
                notificationIdFor(contactId),
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val remoteInput = RemoteInput.Builder(REMOTE_INPUT_KEY)
                .setLabel("Reply via ${channel.label}…")
                .build()
            val replyIntent = Intent(appContext, RelayNotificationActionReceiver::class.java).apply {
                action = ACTION_REPLY
                putExtra(EXTRA_CONTACT_ID, contactId)
                putExtra(EXTRA_CHANNEL_CODE, channel.code)
            }
            val replyPi = PendingIntent.getBroadcast(
                appContext,
                notificationIdFor(contactId) + 10000,
                replyIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            val replyAction = NotificationCompat.Action.Builder(
                android.R.drawable.ic_menu_send,
                "Reply",
                replyPi,
            ).addRemoteInput(remoteInput).setAllowGeneratedReplies(true).build()

            val markReadIntent = Intent(appContext, RelayNotificationActionReceiver::class.java).apply {
                action = ACTION_MARK_READ
                putExtra(EXTRA_CONTACT_ID, contactId)
            }
            val markReadPi = PendingIntent.getBroadcast(
                appContext,
                notificationIdFor(contactId) + 20000,
                markReadIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val markReadAction = NotificationCompat.Action.Builder(
                android.R.drawable.ic_menu_view,
                "VU ✓",
                markReadPi,
            ).build()

            val notif = NotificationCompat.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(smallIconResFor(channel))
                .setColor(accentColorFor(channel))
                .setSubText(channel.label)
                .setLargeIcon(avatarBmp)
                .setShortcutId(shortcutId)
                .setLocusId(LocusIdCompat(shortcutId))
                .addPerson(conversationPerson)
                .setStyle(style)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setOnlyAlertOnce(silentRefresh)
                .setAutoCancel(true)
                .setGroup(GROUP_KEY)
                .setContentIntent(openPi)
                .addAction(replyAction)
                .addAction(markReadAction)
                .build()

            nm.notify(notificationIdFor(contactId), notif)
            updateGroupSummary(appContext, nm)
            // Gateway messages can arrive before the inbox's avatar backfill runs.
            if (resolvedAvatar == null && !silentRefresh && channel != RelayChannel.SMS) {
                val key = contact?.identities?.firstOrNull { it.channel == channel }?.externalKey.orEmpty()
                avatarScope.launch {
                    runCatching {
                        val path = RelayAvatars.resolveShortcutOrGatewayAvatar(
                            appContext, channel, "", key, displayName, contactId,
                        )
                        if (path != null) refreshIfActive(appContext, contactId)
                    }.onFailure { Log.d(TAG, "Avatar refresh failed", it) }
                }
            }
            return true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to post Relay notification: ${t.message}")
            return false
        }
    }
}

class RelayNotificationActionReceiver : BroadcastReceiver() {
    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val contactId = intent.getLongExtra(RelayNotificationPoster.EXTRA_CONTACT_ID, -1L)
        if (contactId <= 0L) return
        val appContext = context.applicationContext

        when (action) {
            RelayNotificationPoster.ACTION_MARK_READ -> {
                RelayNotificationPoster.cancelForContact(appContext, contactId)
                scope.launch {
                    val contact = RelayStore.contacts.value.firstOrNull { it.id == contactId }
                    if (contact != null) {
                        RelayNotificationIngestor.sendMarkAsRead(appContext, contact)
                    } else {
                        RelayStore.markReadLocally(appContext, contactId)
                    }
                }
            }

            RelayNotificationPoster.ACTION_REPLY -> {
                val replyText = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(RelayNotificationPoster.REMOTE_INPUT_KEY)
                    ?.toString()
                    ?.trim()
                    .orEmpty()
                if (replyText.isEmpty()) return
                val channelCode = intent.getStringExtra(RelayNotificationPoster.EXTRA_CHANNEL_CODE).orEmpty()
                RelayNotificationPoster.cancelForContact(appContext, contactId)
                scope.launch {
                    val contact = RelayStore.contacts.value.firstOrNull { it.id == contactId } ?: return@launch
                    val canonical = RelayStore.canonicalIdentitiesByChannel(contact.identities, contact.lastMessage)
                    val identity = canonical.firstOrNull { it.channel.code.equals(channelCode, ignoreCase = true) }
                        ?: canonical.firstOrNull()
                        ?: return@launch
                    RelayOutbox.enqueue(appContext, contactId, identity, replyText, "", "")
                }
            }
        }
    }
}
