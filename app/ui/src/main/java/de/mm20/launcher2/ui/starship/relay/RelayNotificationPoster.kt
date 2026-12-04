package de.mm20.launcher2.ui.starship.relay

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.graphics.drawable.IconCompat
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
    private const val KEY_SUPPRESS_SOURCE = "relay_suppress_source_notifs"
    const val CHANNEL_ID = "relay_messages"
    const val GROUP_KEY = "de.mm20.launcher2.relay.MESSAGES"
    const val EXTRA_CONTACT_ID = "relay_contact_id"
    const val EXTRA_CHANNEL_CODE = "relay_channel_code"
    const val ACTION_REPLY = "de.mm20.launcher2.relay.ACTION_REPLY"
    const val ACTION_MARK_READ = "de.mm20.launcher2.relay.ACTION_MARK_READ"
    const val REMOTE_INPUT_KEY = "relay_reply_text"

    private const val NOTIF_ID_BASE = 84000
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

    fun isSuppressSourceEnabled(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SUPPRESS_SOURCE, false)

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

    fun cancelForContact(context: Context, contactId: Long) {
        val nm = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return
        nm.cancel(notificationIdFor(contactId))
    }

    fun notifyIncomingMessage(
        context: Context,
        contactId: Long,
        channel: RelayChannel,
        contactTitle: String,
        sender: String,
        body: String,
        timestamp: Long,
    ) {
        val appContext = context.applicationContext
        if (contactId <= 0L) return
        if (!isEnabled(appContext)) return
        if (activeVisibleContactId == contactId) return
        val cleanBody = body.trim()
        if (cleanBody.isEmpty() || cleanBody.equals("null", ignoreCase = true) || cleanBody.equals("none", ignoreCase = true)) {
            return
        }
        // Debounce duplicate NotificationPosted bursts for the same timestamp
        val prevTs = lastPostedTsByContact[contactId] ?: 0L
        if (timestamp <= prevTs && timestamp > 0L) return
        lastPostedTsByContact[contactId] = timestamp

        try {
            ensureChannel(appContext)
            val nm = appContext.getSystemService(NotificationManager::class.java) ?: return

            val contact = RelayStore.contacts.value.firstOrNull { it.id == contactId }
            val displayName = contact?.displayName?.takeIf { it.isNotBlank() } ?: contactTitle.ifBlank { sender }
            val avatarIcon = contact?.avatarPath
                ?.takeIf { it.isNotBlank() }
                ?.let { File(it) }
                ?.takeIf { it.isFile }
                ?.let { runCatching { BitmapFactory.decodeFile(it.absolutePath) }.getOrNull() }
                ?.let { IconCompat.createWithBitmap(it) }

            val me = Person.Builder().setName("Thomas").build()
            val senderLabel = if (sender.isNotBlank() && !sender.equals(displayName, ignoreCase = true)) {
                "$sender · ${channel.code}"
            } else {
                "$displayName · ${channel.code}"
            }
            val senderPerson = Person.Builder()
                .setName(senderLabel)
                .apply { if (avatarIcon != null) setIcon(avatarIcon) }
                .build()

            val style = NotificationCompat.MessagingStyle(me)
                .setConversationTitle("$displayName (${channel.code})")
                .setGroupConversation(!sender.equals(displayName, ignoreCase = true))

            // Include up to the last 4 unread messages in this thread for rich context
            val recentUnread = RelayStore.getMessagesForContact(appContext, contactId)
                .filter { !it.isOutgoing && !it.isReadLocally && !it.body.equals("null", ignoreCase = true) }
                .takeLast(4)

            if (recentUnread.isNotEmpty()) {
                for (m in recentUnread) {
                    val p = Person.Builder()
                        .setName("${m.sender.ifBlank { displayName }} · ${m.channel.code}")
                        .apply { if (avatarIcon != null) setIcon(avatarIcon) }
                        .build()
                    style.addMessage(m.body, m.timestamp, p)
                }
            } else {
                style.addMessage(cleanBody, if (timestamp > 0L) timestamp else System.currentTimeMillis(), senderPerson)
            }

            val openIntent = Intent(appContext, RelayInboxActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_CONTACT_ID, contactId)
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
                .setSmallIcon(android.R.drawable.sym_action_chat)
                .setStyle(style)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setGroup(GROUP_KEY)
                .setContentIntent(openPi)
                .addAction(replyAction)
                .addAction(markReadAction)
                .build()

            nm.notify(notificationIdFor(contactId), notif)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to post Relay notification: ${t.message}")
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
                    val identity = contact.identities.firstOrNull { it.channel.code.equals(channelCode, ignoreCase = true) }
                        ?: contact.identities.firstOrNull()
                        ?: return@launch
                    RelayNotificationIngestor.sendReply(appContext, contactId, identity, replyText)
                }
            }
        }
    }
}
