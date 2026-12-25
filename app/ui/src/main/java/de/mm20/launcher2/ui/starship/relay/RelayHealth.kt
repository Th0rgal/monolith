package de.mm20.launcher2.ui.starship.relay

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal fun shouldAlertSms(ageMs: Long, read: Boolean, outgoing: Boolean, history: Boolean) =
    !read && !outgoing && !history && ageMs in -5000L..900_000L

internal fun shouldWarnConnection(elapsed: Long, problem: String, previous: String) =
    elapsed >= 30_000L && problem.isNotBlank() && problem != previous

internal object RelayHealth {
    private const val ID = 83997
    private const val CHANNEL = "relay_connections"
    private val current = MutableStateFlow<Map<String, String>>(emptyMap())
    val issues = current.asStateFlow()
    private var since: Long? = null
    private var posted = ""

    @Synchronized
    fun report(key: String, problem: String?) {
        current.value = if (problem == null) current.value - key else current.value + (key to problem)
    }

    // Surface failures immediately in the inbox. Alert once after a sustained outage.
    @Synchronized
    fun check(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val allowed = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
        report("listener", when {
            !allowed -> "Enable notification access for calls and messages"
            !de.mm20.launcher2.notifications.NotificationService.listenerConnected -> "Call and message listener disconnected"
            else -> null
        })
        report("send", if (context.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED)
            null else "Allow SMS sending in Android settings")
        report("alerts", if (!nm.areNotificationsEnabled() ||
            nm.getNotificationChannel(RelayNotificationPoster.CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE)
            "Allow Relay notifications in Android settings" else null)
        val problems = current.value.values + RelayBridgeClient.bridges.value.filter { it.needsAttention }
            .map { "${it.label} sync paused" }
        if (problems.isEmpty() || !RelayNotificationPoster.isEnabled(context)) {
            since = null
            posted = ""
            nm.cancel(ID)
            return
        }
        val now = SystemClock.elapsedRealtime()
        val start = since ?: now.also { since = it }
        val detail = problems.distinct().joinToString("\n")
        if (!shouldWarnConnection(now - start, detail, posted)) return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Relay connections", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, ID, Intent(context, RelayInboxActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(ID, NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_error).setOnlyAlertOnce(true)
            .setContentTitle("Relay needs attention").setContentText(problems.first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail)).setContentIntent(open)
            .setAutoCancel(true).build())
        posted = detail
    }
}
