package de.mm20.launcher2.ui.starship.relay

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import de.mm20.launcher2.ui.R
import de.mm20.launcher2.ui.starship.StarshipBanner
import de.mm20.launcher2.ui.starship.StarshipBannerBus
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Two-tier notification engine for Relay so Thomas can rely on Relay directly without needing
 * WhatsApp/Telegram/Signal notifications enabled:
 *
 * - **Favorites (`contact.isPinned == true`)**:
 *   1. Posted to [CHANNEL_FAVORITES_PRIORITY] (`IMPORTANCE_HIGH`, `setBypassDnd(true)`), with inline Reply + Mark as Read.
 *   2. Immediately fires [StarshipBannerBus] so a frosted-glass ephemeral banner slides over the screen
 *      (both Display 0 and Display 1 Razr cover screen), even when Android Do Not Disturb is enabled.
 * - **Non-favorites (`contact.isPinned == false`)**:
 *   - Posted quietly to [CHANNEL_MESSAGES_QUIET] (`IMPORTANCE_LOW`, silent, no pop-up, no DND bypass),
 *     visible only when opening the notification shade.
 */
object RelayNotifications {
    private const val TAG = "RelayNotifications"

    const val CHANNEL_FAVORITES_PRIORITY = "relay_favorites_priority"
    const val CHANNEL_MESSAGES_QUIET = "relay_messages_quiet"

    const val ACTION_INLINE_REPLY = "de.mm20.launcher2.relay.ACTION_INLINE_REPLY"
    const val ACTION_MARK_READ = "de.mm20.launcher2.relay.ACTION_MARK_READ"
    const val EXTRA_CONTACT_ID = "relay_contact_id"
    const val KEY_INLINE_REPLY = "relay_inline_reply_text"

    private const val FRESH_MESSAGE_WINDOW_MS = 5 * 60 * 1000L
    private const val NOTIFICATION_ID_BASE = 410_000

    /** Currently open thread in [RelayInboxActivity]; suppresses redundant notifications for that thread. */
    @Volatile
    var activeOpenContactId: Long? = null

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val favChannel = NotificationChannel(
            CHANNEL_FAVORITES_PRIORITY,
            "Relay — Favorites (Priority)",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Messages from Relay favorite conversations. Pops over screen and bypasses Do Not Disturb."
            setBypassDnd(true)
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        val quietChannel = NotificationChannel(
            CHANNEL_MESSAGES_QUIET,
            "Relay — Messages (Quiet Tray)",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Non-favorite Relay messages. Delivered silently to the notification shade without popping up."
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        nm.createNotificationChannel(favChannel)
        nm.createNotificationChannel(quietChannel)
    }

    fun notificationIdFor(contactId: Long): Int =
        NOTIFICATION_ID_BASE + (contactId.toInt() and 0x0FFF)

    fun cancelForContact(context: Context, contactId: Long) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(notificationIdFor(contactId))
        }
    }

    /**
     * Dispatches a newly ingested incoming Relay message into either the Priority Favorite tier
     * (Android DND-bypassing notification + Monolith ephemeral over-screen banner) or the Quiet
     * tray-only tier.
     */
    fun onNewIncomingMessage(
        context: Context,
        contactId: Long,
        channel: RelayChannel,
        sender: String,
        body: String,
        timestampMs: Long,
    ) {
        if (contactId <= 0L) return
        if (activeOpenContactId == contactId) return
        // Never fire alerts for historical sync backfill older than 5 minutes.
        if (timestampMs > 0L && (System.currentTimeMillis() - timestampMs) > FRESH_MESSAGE_WINDOW_MS) return

        val appCtx = context.applicationContext
        val meta = RelayStore.getContactNotificationMeta(appCtx, contactId) ?: return
        if (meta.isArchived) return

        ensureChannels(appCtx)

        val title = meta.displayName.ifBlank { sender.ifBlank { channel.label } }
        val preview = when {
            body.isNotBlank() && sender.isNotBlank() && !sender.equals(title, ignoreCase = true) ->
                "$sender: $body"
            body.isNotBlank() -> body
            else -> "New media message"
        }

        val openIntent = Intent(appCtx, RelayInboxActivity::class.java).apply {
            putExtra(EXTRA_CONTACT_ID, contactId)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val notifId = notificationIdFor(contactId)
        val openPendingIntent = PendingIntent.getActivity(
            appCtx,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        // 1. If Favorite -> immediately show Monolith ephemeral over-screen banner (even in DND!)
        if (meta.isPinned) {
            StarshipBannerBus.post(
                StarshipBanner(
                    id = "relay:$contactId:$timestampMs",
                    badge = "RELAY ♥ · ${channel.code}",
                    accentColor = 0xFFE26D6DL,
                    title = title,
                    body = preview,
                    actionLabel = "Open",
                    onTap = {
                        runCatching { openPendingIntent.send() }.onFailure {
                            runCatching { appCtx.startActivity(openIntent) }
                        }
                        StarshipBannerBus.dismissCurrent()
                    },
                    onAction = {
                        runCatching { openPendingIntent.send() }.onFailure {
                            runCatching { appCtx.startActivity(openIntent) }
                        }
                        StarshipBannerBus.dismissCurrent()
                    },
                ),
            )
        }

        // 2. Post the corresponding Android system notification (Priority vs Quiet Tray)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appCtx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val replyInput = RemoteInput.Builder(KEY_INLINE_REPLY)
            .setLabel("Reply via ${channel.label}")
            .build()
        val replyIntent = Intent(appCtx, RelayNotificationActionReceiver::class.java).apply {
            action = ACTION_INLINE_REPLY
            putExtra(EXTRA_CONTACT_ID, contactId)
        }
        val replyPendingIntent = PendingIntent.getBroadcast(
            appCtx,
            notifId + 10_000,
            replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        val replyAction = NotificationCompat.Action.Builder(0, "Reply", replyPendingIntent)
            .addRemoteInput(replyInput)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .build()

        val markReadIntent = Intent(appCtx, RelayNotificationActionReceiver::class.java).apply {
            action = ACTION_MARK_READ
            putExtra(EXTRA_CONTACT_ID, contactId)
        }
        val markReadPendingIntent = PendingIntent.getBroadcast(
            appCtx,
            notifId + 20_000,
            markReadIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val channelId = if (meta.isPinned) CHANNEL_FAVORITES_PRIORITY else CHANNEL_MESSAGES_QUIET
        val extras = Bundle().apply {
            putBoolean(StarshipBannerBus.EXTRA_MONOLITH_BANNER, meta.isPinned)
            putString(StarshipBannerBus.EXTRA_MONOLITH_TIER, if (meta.isPinned) "priority" else "quiet")
            putString(StarshipBannerBus.EXTRA_MONOLITH_BADGE, if (meta.isPinned) "RELAY ♥" else "RELAY")
            putLong(EXTRA_CONTACT_ID, contactId)
        }

        val builder = NotificationCompat.Builder(appCtx, channelId)
            .setSmallIcon(R.drawable.ic_relay_monochrome)
            .setContentTitle(title)
            .setContentText(preview)
            .setSubText(if (meta.isPinned) "Favorite · ${channel.label}" else channel.label)
            .setStyle(NotificationCompat.BigTextStyle().bigText(preview))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(if (meta.isPinned) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)
            .setSilent(!meta.isPinned)
            .setAutoCancel(true)
            .setGroup(if (meta.isPinned) "relay_favorites" else "relay_quiet")
            .setContentIntent(openPendingIntent)
            .addExtras(extras)
            .addAction(replyAction)
            .addAction(0, "Mark read", markReadPendingIntent)

        meta.avatarPath?.let { path ->
            runCatching {
                val f = File(path)
                if (f.exists()) {
                    BitmapFactory.decodeFile(f.absolutePath)?.let { bmp ->
                        builder.setLargeIcon(bmp)
                    }
                }
            }
        }

        try {
            NotificationManagerCompat.from(appCtx).notify(notifId, builder.build())
        } catch (t: Throwable) {
            Log.w(TAG, "notify failed: ${t.message}")
        }
    }
}

class RelayNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val contactId = intent.getLongExtra(RelayNotifications.EXTRA_CONTACT_ID, -1L)
        if (contactId <= 0L) return
        val appCtx = context.applicationContext

        when (intent.action) {
            RelayNotifications.ACTION_MARK_READ -> {
                val pending = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        RelayStore.init(appCtx)
                        RelayStore.markReadLocally(appCtx, contactId)
                        RelayStore.contacts.value.firstOrNull { it.id == contactId }?.let { c ->
                            RelayNotificationIngestor.sendMarkAsRead(appCtx, c)
                        }
                        RelayNotifications.cancelForContact(appCtx, contactId)
                    } finally {
                        pending.finish()
                    }
                }
            }
            RelayNotifications.ACTION_INLINE_REPLY -> {
                val replyText = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(RelayNotifications.KEY_INLINE_REPLY)
                    ?.toString()
                    ?.trim()
                    .orEmpty()
                if (replyText.isBlank()) return
                val pending = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        RelayStore.init(appCtx)
                        val identity = RelayStore.getIdentitiesForContact(appCtx, contactId).firstOrNull()
                        if (identity != null) {
                            RelayNotificationIngestor.sendReply(appCtx, contactId, identity, replyText)
                            RelayStore.markReadLocally(appCtx, contactId)
                        }
                        RelayNotifications.cancelForContact(appCtx, contactId)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }
}
