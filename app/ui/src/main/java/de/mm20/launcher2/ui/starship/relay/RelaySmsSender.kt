package de.mm20.launcher2.ui.starship.relay

import android.app.Activity
import android.app.PendingIntent
import android.content.*
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Wait on a background worker for Android's sent result for every segment. */
internal fun sendRelaySms(context: Context, phone: String, text: String): String? {
    @Suppress("DEPRECATION")
    val manager = SmsManager.getDefault()
    val parts = manager.divideMessage(text)
    require(parts.isNotEmpty())
    val action = context.packageName + ".RELAY_SMS_SENT." + UUID.randomUUID()
    val results = SmsResults(parts.size)
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            results.record(intent.getIntExtra("part", -1), resultCode == Activity.RESULT_OK)
        }
    }
    ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
    try {
        val callbacks = ArrayList(parts.indices.map { index ->
            PendingIntent.getBroadcast(context, index,
                Intent(action).setPackage(context.packageName).putExtra("part", index),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
        })
        if (parts.size == 1) manager.sendTextMessage(phone, null, text, callbacks.first(), null)
        else manager.sendMultipartTextMessage(phone, null, parts, callbacks, null)
        return results.await(60_000)
    } finally {
        context.unregisterReceiver(receiver)
    }
}

internal class SmsResults(private val size: Int) {
    private val done = CountDownLatch(size)
    private val seen = mutableSetOf<Int>()
    private var successes = 0

    @Synchronized
    fun record(part: Int, ok: Boolean) {
        if (part !in 0 until size || !seen.add(part)) return
        if (ok) successes++
        done.countDown()
    }

    fun await(timeoutMs: Long): String? = when {
        !done.await(timeoutMs, TimeUnit.MILLISECONDS) -> "SMS unconfirmed. Check Messages before retrying."
        successes == size -> null
        successes == 0 -> "SMS failed. Check your SIM and mobile signal."
        else -> "Multipart SMS unconfirmed. Some parts failed. Check Messages before retrying."
    }
}
