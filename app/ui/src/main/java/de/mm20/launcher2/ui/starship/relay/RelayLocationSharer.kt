package de.mm20.launcher2.ui.starship.relay

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

data class ActiveLiveLocationShare(
    val contactId: Long,
    val channel: RelayChannel,
    val chatJid: String,
    val msgId: String,
    val expiresAtMs: Long,
    val targetTitle: String,
    val lastLat: Double,
    val lastLon: Double,
)

/**
 * Handles one-tap static location sharing and temporary live location streaming
 * for Relay (native live location on Telegram & WhatsApp, static pin / Maps link on Signal & SMS).
 */
object RelayLocationSharer {
    private const val TAG = "RelayLocation"
    private const val LIVE_UPDATE_INTERVAL_MS = 30_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var liveJob: Job? = null

    private val _activeShare = MutableStateFlow<ActiveLiveLocationShare?>(null)
    val activeShare: StateFlow<ActiveLiveLocationShare?> = _activeShare.asStateFlow()

    fun supportsLiveLocation(channel: RelayChannel): Boolean =
        channel == RelayChannel.WHATSAPP || channel == RelayChannel.TELEGRAM

    fun hasLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    @SuppressLint("MissingPermission")
    suspend fun fetchCurrentLocation(context: Context): Location? {
        if (!hasLocationPermission(context)) return null
        val lm = context.applicationContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return null

        // Try a fresh single fix on API 30+ (up to 6s), preferring fused/gps/network
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val providers = buildList {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && lm.allProviders.contains(LocationManager.FUSED_PROVIDER)) {
                    add(LocationManager.FUSED_PROVIDER)
                }
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) add(LocationManager.GPS_PROVIDER)
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) add(LocationManager.NETWORK_PROVIDER)
            }
            for (provider in providers) {
                val loc = withTimeoutOrNull(4_500L) {
                    suspendCancellableCoroutine<Location?> { cont ->
                        val cs = CancellationSignal()
                        cont.invokeOnCancellation { cs.cancel() }
                        try {
                            lm.getCurrentLocation(provider, cs, context.mainExecutor) { result ->
                                if (cont.isActive) cont.resume(result)
                            }
                        } catch (_: Throwable) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                }
                if (loc != null) return loc
            }
        }

        // Fallback to freshest lastKnownLocation
        var best: Location? = null
        for (provider in lm.allProviders) {
            val cand = runCatching { lm.getLastKnownLocation(provider) }.getOrNull() ?: continue
            if (best == null || cand.time > best.time) {
                best = cand
            }
        }
        return best
    }

    suspend fun shareLocation(
        context: Context,
        contactId: Long,
        identity: RelayIdentity,
        liveDurationSec: Int = 0,
    ): Pair<Boolean, String?> {
        val appContext = context.applicationContext
        if (!hasLocationPermission(appContext)) {
            return false to "Location permission not granted"
        }
        val loc = fetchCurrentLocation(appContext)
            ?: return false to "Could not acquire GPS/network location"

        val lat = loc.latitude
        val lon = loc.longitude
        val acc = loc.accuracy.toInt().coerceIn(5, 500)
        val effectiveLiveSec = if (supportsLiveLocation(identity.channel)) liveDurationSec.coerceAtLeast(0) else 0

        if (identity.channel == RelayChannel.SMS) {
            return try {
                val phone = identity.phoneOrHandle.ifBlank { identity.rawTitle }
                val text = String.format(Locale.US, "📍 https://maps.google.com/?q=%.6f,%.6f", lat, lon)
                @Suppress("DEPRECATION")
                SmsManager.getDefault().sendTextMessage(phone, null, text, null, null)
                RelayStore.recordOutgoingMessage(appContext, contactId, identity.channel, identity.conversationKey, text,
                    newSmsRoute = identity.takeIf { it.id < 0 })
                true to null
            } catch (t: Throwable) {
                false to (t.message ?: "SMS location send failed")
            }
        }

        val chatJid = identity.externalKey.ifBlank { identity.conversationKey }
        val res = RelayBridgeClient.sendLocationBlocking(
            context = appContext,
            channelCode = identity.channel.code,
            chatJid = chatJid,
            phoneOrHandle = identity.phoneOrHandle,
            rawTitle = identity.rawTitle,
            latitude = lat,
            longitude = lon,
            accuracyM = acc,
            liveDurationSec = effectiveLiveSec,
        )
        if (!res.ok) {
            return false to res.error.ifBlank { "Location send failed" }
        }

        val summary = if (effectiveLiveSec > 0) {
            val durLabel = if (effectiveLiveSec >= 3600) "${effectiveLiveSec / 3600}h" else "${effectiveLiveSec / 60}m"
            String.format(Locale.US, "📍 Live location (%s) · %.5f, %.5f", durLabel, lat, lon)
        } else {
            String.format(Locale.US, "📍 Location · %.5f, %.5f", lat, lon)
        }
        RelayStore.recordOutgoingMessage(appContext, contactId, identity.channel, identity.conversationKey, summary)

        if (effectiveLiveSec > 0 && res.live) {
            val resolvedJid = res.chatJid.ifBlank { chatJid }
            val expiresAtMs = if (res.expiresAt > 0L) res.expiresAt * 1000L else System.currentTimeMillis() + effectiveLiveSec * 1000L
            startLiveUpdates(
                appContext = appContext,
                share = ActiveLiveLocationShare(
                    contactId = contactId,
                    channel = identity.channel,
                    chatJid = resolvedJid,
                    msgId = res.msgId,
                    expiresAtMs = expiresAtMs,
                    targetTitle = identity.rawTitle.ifBlank { resolvedJid },
                    lastLat = lat,
                    lastLon = lon,
                ),
            )
        }

        return true to null
    }

    private fun startLiveUpdates(appContext: Context, share: ActiveLiveLocationShare) {
        liveJob?.cancel()
        _activeShare.value = share
        liveJob = scope.launch {
            while (isActive && System.currentTimeMillis() < share.expiresAtMs) {
                delay(LIVE_UPDATE_INTERVAL_MS)
                if (!isActive || System.currentTimeMillis() >= share.expiresAtMs) break
                val current = _activeShare.value ?: break
                val loc = runCatching { fetchCurrentLocation(appContext) }.getOrNull() ?: continue
                val ok = RelayBridgeClient.updateLocationBlocking(
                    context = appContext,
                    channelCode = current.channel.code,
                    chatJid = current.chatJid,
                    msgId = current.msgId,
                    latitude = loc.latitude,
                    longitude = loc.longitude,
                    accuracyM = loc.accuracy.toInt().coerceIn(5, 500),
                    stop = false,
                )
                if (ok) {
                    _activeShare.value = current.copy(lastLat = loc.latitude, lastLon = loc.longitude)
                }
            }
            // Cleanly stop when expired
            val last = _activeShare.value
            if (last != null && last.msgId == share.msgId) {
                runCatching {
                    RelayBridgeClient.updateLocationBlocking(
                        context = appContext,
                        channelCode = last.channel.code,
                        chatJid = last.chatJid,
                        msgId = last.msgId,
                        latitude = last.lastLat,
                        longitude = last.lastLon,
                        stop = true,
                    )
                }
                _activeShare.value = null
            }
        }
    }

    fun stopLiveShare(context: Context) {
        val appContext = context.applicationContext
        val current = _activeShare.value ?: return
        liveJob?.cancel()
        liveJob = null
        _activeShare.value = null
        scope.launch {
            runCatching {
                RelayBridgeClient.updateLocationBlocking(
                    context = appContext,
                    channelCode = current.channel.code,
                    chatJid = current.chatJid,
                    msgId = current.msgId,
                    latitude = current.lastLat,
                    longitude = current.lastLon,
                    stop = true,
                )
            }.onFailure {
                Log.d(TAG, "stopLiveShare error: ${it.message}")
            }
        }
    }
}
