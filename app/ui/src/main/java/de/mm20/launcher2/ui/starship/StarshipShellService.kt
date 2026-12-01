package de.mm20.launcher2.ui.starship

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import de.mm20.launcher2.ui.launcher.LauncherActivity
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

data class StarshipMedia(
    val title: String,
    val artist: String,
    val isPlaying: Boolean,
    val controller: MediaController?,
)

enum class AgentPhase { Idle, Listening, Thinking, Replying }

data class MonolithAgentUi(
    val phase: AgentPhase = AgentPhase.Idle,
    val transcript: String = "",
    val reply: String = "",
    val actionTaken: String? = null,
)

object StarshipLiveState {
    private val _media = MutableStateFlow<StarshipMedia?>(null)
    val media = _media.asStateFlow()

    private val _agent = MutableStateFlow(MonolithAgentUi())
    val agent = _agent.asStateFlow()

    fun updateMedia(m: StarshipMedia?) {
        _media.value = m
    }

    fun updateAgent(ui: MonolithAgentUi) {
        _agent.value = ui
    }

    fun resetAgent() {
        _agent.value = MonolithAgentUi()
    }
}

private class StarshipOverlayOwner : LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val viewModelStore = ViewModelStore()
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    fun start() {
        savedStateController.performAttach()
        savedStateController.performRestore(Bundle())
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun stop() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        viewModelStore.clear()
    }
}

/**
 * Unified Starship background service:
 * 1. Automatically swaps Dark (darkened portrait-lisbon-greenhouse-oculus) and
 *    Light (portrait-sanqingshan-lone-pine-pinnacle) wallpapers on theme change.
 * 2. Renders an active-only Dynamic Island pill around the punch-hole camera
 *    (View.GONE at rest, clickable when Spotify/media is playing).
 */
class StarshipShellService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var mainWindowContext: Context? = null
    private var windowManager: WindowManager? = null
    private var displayManager: android.hardware.display.DisplayManager? = null
    private var displayListener: android.hardware.display.DisplayManager.DisplayListener? = null
    private var composeView: ComposeView? = null
    private var bannerViewRef: ComposeView? = null
    private var auraViewRef: ComposeView? = null
    private var auraParamsRef: WindowManager.LayoutParams? = null
    private var backdropViewRef: View? = null
    private var backdropParamsRef: WindowManager.LayoutParams? = null
    private var bottomDialogRef: android.app.Dialog? = null
    private var coverWindowManager: WindowManager? = null
    private var coverIslandViewRef: ComposeView? = null
    private var coverBannerViewRef: ComposeView? = null
    private var overlayOwner: StarshipOverlayOwner? = null
    private var mediaManager: MediaSessionManager? = null
    private var connectivityManager: ConnectivityManager? = null
    private var wifiSignalCallback: ConnectivityManager.NetworkCallback? = null
    private var lastAppliedDark: Boolean? = null
    private val mainDisplayOn = MutableStateFlow(true)

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        syncMedia(list)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        runCatching {
            de.mm20.launcher2.ui.starship.relay.RelayStore.init(this)
            de.mm20.launcher2.ui.starship.relay.RelayNotifications.ensureChannels(this)
        }.onFailure {
            android.util.Log.e("StarshipShell", "RelayStore.init failed (non-fatal)", it)
        }
        de.mm20.launcher2.notifications.NotificationService.onRawNotificationPosted = { ctx, sbn ->
            de.mm20.launcher2.ui.starship.relay.RelayNotificationIngestor.onNotificationPosted(ctx, sbn)
            StarshipBannerBus.onExternalNotificationPosted(ctx, sbn)
        }
        startForegroundNotification()
        // Lightweight background Relay gateway poll so Favorites still alert even if WhatsApp/TG/SG are muted or removed
        serviceScope.launch {
            while (true) {
                kotlinx.coroutines.delay(20_000L)
                runCatching {
                    de.mm20.launcher2.ui.starship.relay.RelayTextSync.syncAsync(applicationContext)
                }
            }
        }
        de.mm20.launcher2.ui.starship.paloma.PalomaAgentMcpServer.ensureStarted(this)
        runCatching { setupMediaObserver() }.onFailure { android.util.Log.e("StarshipShell", "setupMediaObserver failed", it) }
        runCatching { setupWifiSignalSync() }.onFailure { android.util.Log.e("StarshipShell", "setupWifiSignalSync failed", it) }
        if (Settings.canDrawOverlays(this)) {
            runCatching { attachOverlay() }.onFailure { android.util.Log.e("StarshipShell", "attachOverlay failed", it) }
        }
        runCatching { syncWallpaperForMode(isNightMode(resources.configuration)) }
            .onFailure { android.util.Log.e("StarshipShell", "syncWallpaperForMode failed", it) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        syncWallpaperForMode(isNightMode(newConfig))
        mainHandler.post {
            mainDisplayOn.value = isMainDisplayActive()
            syncMainOverlayBounds()
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var lastVoiceStartMs: Long = 0L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SYNC_WALLPAPER -> {
                lastAppliedDark = null
                syncWallpaperForMode(isNightMode(resources.configuration))
            }
            ACTION_PALOMA_PREWARM -> {
                de.mm20.launcher2.ui.starship.paloma.PalomaConfig.prewarmConnections(this)
            }
            ACTION_VOICE_AGENT -> {
                val injected = intent.getStringExtra("prompt")?.trim().orEmpty()
                if (injected.isNotEmpty()) {
                    de.mm20.launcher2.ui.starship.paloma.PalomaHarness.submitPrompt(this, injected, showOverlay = true)
                } else {
                    val curPhase = de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state.value.phase
                    val isSpeaking = de.mm20.launcher2.ui.starship.paloma.PalomaHarness.isSpeakingNow()
                    val nowMs = android.os.SystemClock.elapsedRealtime()
                    if (curPhase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.Listening && nowMs - lastVoiceStartMs < 500L) {
                        // Ignore hardware key bounce within 500ms of starting voice capture
                    } else if (isSpeaking ||
                        curPhase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.Listening ||
                        curPhase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.Thinking ||
                        curPhase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.Streaming ||
                        curPhase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.ControllingPhone
                    ) {
                        // First click while speaking/active interrupts immediately without starting listening;
                        // a second click then starts voice capture cleanly.
                        mainHandler.post {
                            try {
                                speechRecognizer?.cancel()
                                speechRecognizer?.destroy()
                                speechRecognizer = null
                            } catch (_: Throwable) {
                            }
                        }
                        de.mm20.launcher2.ui.starship.paloma.MonolithSpeechService.stopCapture()
                        de.mm20.launcher2.ui.starship.paloma.PalomaHarness.stopActiveRun()
                    } else {
                        lastVoiceStartMs = nowMs
                        startPalomaVoiceCapture()
                    }
                }
            }
        }
        return START_STICKY
    }

    private fun startPalomaVoiceCapture() {
        de.mm20.launcher2.ui.starship.paloma.PalomaHarness.stopSpeaking()
        de.mm20.launcher2.ui.starship.paloma.PalomaConfig.prewarmConnections(this)
        de.mm20.launcher2.ui.starship.paloma.PalomaHarness.updateListening("Listening…", 0.08f)
        de.mm20.launcher2.ui.starship.paloma.MonolithSpeechService.captureAndTranscribe(
            context = this,
            onAmplitude = { amp ->
                de.mm20.launcher2.ui.starship.paloma.PalomaHarness.updateListening(
                    de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state.value.liveTranscript.ifBlank { "Listening…" },
                    amp,
                )
            },
            onPartialTranscript = { partial ->
                val amp = de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state.value.micAmplitude
                de.mm20.launcher2.ui.starship.paloma.PalomaHarness.updateListening(partial, amp)
            },
            onFinalTranscript = { text ->
                android.util.Log.d("StarshipShell", "Paloma transcript: $text")
                de.mm20.launcher2.ui.starship.paloma.PalomaHarness.submitPrompt(this, text, showOverlay = true)
            },
            onError = { err ->
                android.util.Log.w("StarshipShell", "Paloma STT error: $err")
                if (err.isBlank()) {
                    de.mm20.launcher2.ui.starship.paloma.PalomaHarness.dismissOverlay(this)
                } else {
                    de.mm20.launcher2.ui.starship.paloma.PalomaHarness.showError(err)
                }
            },
        )
    }

    private fun startVoiceCapture() {
        mainHandler.post {
            try {
                speechRecognizer?.destroy()
                if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                    StarshipLiveState.updateAgent(
                        MonolithAgentUi(
                            phase = AgentPhase.Replying,
                            reply = "SpeechRecognizer unavailable on device.",
                        )
                    )
                    return@post
                }
                val sr = SpeechRecognizer.createSpeechRecognizer(this)
                speechRecognizer = sr
                StarshipLiveState.updateAgent(MonolithAgentUi(phase = AgentPhase.Listening, transcript = "Listening…"))
                sr.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(error: Int) {
                        StarshipLiveState.updateAgent(
                            MonolithAgentUi(phase = AgentPhase.Replying, reply = "Voice capture ended (code $error).")
                        )
                    }
                    override fun onPartialResults(partial: Bundle?) {
                        val text = partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                        if (text.isNotEmpty()) {
                            StarshipLiveState.updateAgent(MonolithAgentUi(phase = AgentPhase.Listening, transcript = text))
                        }
                    }
                    override fun onResults(results: Bundle?) {
                        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                        executeAgentPrompt(text)
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val recIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                }
                sr.startListening(recIntent)
            } catch (t: Throwable) {
                StarshipLiveState.updateAgent(
                    MonolithAgentUi(phase = AgentPhase.Replying, reply = "Mic error: ${t.message?.take(60)}")
                )
            }
        }
    }

    private fun executeAgentPrompt(prompt: String) {
        StarshipLiveState.updateAgent(MonolithAgentUi(phase = AgentPhase.Thinking, transcript = prompt))
        serviceScope.launch {
            val res = MonolithAgentHarness.run(this@StarshipShellService, prompt)
            StarshipLiveState.updateAgent(
                MonolithAgentUi(
                    phase = AgentPhase.Replying,
                    transcript = prompt,
                    reply = res.reply,
                    actionTaken = res.actionTaken,
                )
            )
        }
    }

    override fun onDestroy() {
        mainHandler.post { speechRecognizer?.destroy() }
        serviceScope.cancel()
        try {
            mediaManager?.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (_: Throwable) {
        }
        try {
            wifiSignalCallback?.let { connectivityManager?.unregisterNetworkCallback(it) }
        } catch (_: Throwable) {
        }
        wifiSignalCallback = null
        displayListener?.let { listener ->
            try {
                displayManager?.unregisterDisplayListener(listener)
            } catch (_: Throwable) {
            }
        }
        displayListener = null
        bottomDialogRef?.let { d ->
            try {
                if (d.isShowing) d.dismiss()
            } catch (_: Throwable) {
            }
        }
        bottomDialogRef = null
        listOfNotNull(composeView, bannerViewRef, auraViewRef, backdropViewRef).forEach { v ->
            try {
                windowManager?.removeView(v)
            } catch (_: Throwable) {
            }
        }
        composeView = null
        bannerViewRef = null
        auraViewRef = null
        auraParamsRef = null
        backdropViewRef = null
        backdropParamsRef = null
        listOfNotNull(coverIslandViewRef, coverBannerViewRef).forEach { v ->
            try {
                coverWindowManager?.removeView(v)
            } catch (_: Throwable) {
            }
        }
        coverIslandViewRef = null
        coverBannerViewRef = null
        coverWindowManager = null
        mainWindowContext = null
        overlayOwner?.stop()
        overlayOwner = null
        super.onDestroy()
    }

    private fun isNightMode(config: Configuration): Boolean {
        return MonolithLiveWallpaperService.resolveSystemDark(applicationContext, config)
    }

    private fun syncWallpaperForMode(isDark: Boolean) {
        MonolithLiveWallpaperService.syncDarkMode(isDark)
        if (lastAppliedDark == isDark) return
        val fileName = if (isDark) "omarchnix-dark.jpg" else "omarchnix-light.jpg"
        val file = File("/sdcard/Pictures/OmarchnixWallpapers/$fileName")
        if (!file.exists()) return
        lastAppliedDark = isDark
        serviceScope.launch {
            try {
                val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return@launch
                val wm = WallpaperManager.getInstance(this@StarshipShellService)
                // Set Main Home (FLAG_SYSTEM) and Main Lock (FLAG_LOCK) separately so Android 15
                // replaces INITIALIZE_FALLBACK on the lockscreen, plus try Motorola CLI flags (4/8).
                val isMonolithLiveActive = wm.wallpaperInfo?.serviceName?.contains("MonolithLiveWallpaperService") == true
                if (!isMonolithLiveActive) {
                    try {
                        wm.setBitmap(bmp, null, true, WallpaperManager.FLAG_SYSTEM)
                        wm.setBitmap(bmp, null, true, WallpaperManager.FLAG_LOCK)
                    } catch (t: Throwable) {
                        android.util.Log.w("StarshipShell", "Main wallpaper setBitmap failed: ${t.message}")
                    }
                }
                // Keep Motorola's external cover wallpaper synced using user's saved framing from CoverWallpaperConfigActivity
                try {
                    CoverWallpaperPrefs.renderAndApply(this@StarshipShellService, isDark, forceRegenerate = false)
                } catch (_: Throwable) {
                }

                bmp.recycle()
            } catch (_: Throwable) {
            }
        }
    }

    private fun setupWifiSignalSync() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            connectivityManager = cm
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    updateStatusBarIconBlacklist(cm)
                }

                override fun onLost(network: Network) {
                    updateStatusBarIconBlacklist(cm)
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    updateStatusBarIconBlacklist(cm)
                }
            }
            wifiSignalCallback = callback
            cm.registerDefaultNetworkCallback(callback)
            updateStatusBarIconBlacklist(cm)
        } catch (_: Throwable) {
        }
    }

    private fun updateStatusBarIconBlacklist(cm: ConnectivityManager) {
        try {
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            val onWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            val base = "nfc,ims,alarm_clock,bluetooth,volume,mute,headset,rotate,data_saver,managed_profile,zen"
            val value = if (onWifi) "$base,mobile" else base
            Settings.Secure.putString(contentResolver, "icon_blacklist", value)
        } catch (_: Throwable) {
        }
    }

    private fun setupMediaObserver() {
        try {
            val mm = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            mediaManager = mm
            val listenerComponent = ComponentName(
                packageName,
                "de.mm20.launcher2.notifications.NotificationService",
            )
            mm.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent)
            syncMedia(mm.getActiveSessions(listenerComponent))
        } catch (_: Throwable) {
        }
    }

    private fun syncMedia(controllers: List<MediaController>?) {
        val active = controllers?.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        }
        if (active == null) {
            StarshipLiveState.updateMedia(null)
            return
        }
        val meta = active.metadata
        StarshipLiveState.updateMedia(
            StarshipMedia(
                title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty().ifEmpty { "Now Playing" },
                artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
                isPlaying = true,
                controller = active,
            )
        )
    }

    private fun startForegroundNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Starship Shell",
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, LauncherActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )

        val notif = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Monolith")
            .setContentText("Island, Voice Agent & Dark/Light wallpaper sync")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            val hasMic = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            val fgsType = if (hasMic) {
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
            startForeground(NOTIF_ID, notif, fgsType)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun isMainDisplayActive(): Boolean {
        val dm = displayManager
            ?: (getSystemService(Context.DISPLAY_SERVICE) as? android.hardware.display.DisplayManager)
            ?: return true
        val d0 = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        val d1 = dm.displays.firstOrNull {
            it.displayId != android.view.Display.DEFAULT_DISPLAY &&
                it.state == android.view.Display.STATE_ON
        }
        if (d1 != null && (d0 == null || d0.state != android.view.Display.STATE_ON)) {
            return false
        }
        return d0 == null || d0.state == android.view.Display.STATE_ON
    }

    private fun resolveMainDisplayBounds(wm: WindowManager): android.graphics.Rect {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.maximumWindowMetrics.bounds
        } else {
            val dm = (mainWindowContext ?: this).resources.displayMetrics
            android.graphics.Rect(0, 0, dm.widthPixels, dm.heightPixels)
        }
    }

    private fun syncMainOverlayBounds(forceUpdateAura: Boolean = false) {
        val wm = windowManager ?: return
        val bounds = resolveMainDisplayBounds(wm)
        val w = bounds.width()
        val h = bounds.height()
        if (w <= 0 || h <= 0) return

        val aura = auraViewRef
        val auraLp = auraParamsRef
        if (aura != null && auraLp != null) {
            val changed = auraLp.width != w ||
                auraLp.height != h ||
                auraLp.x != 0 ||
                auraLp.y != 0 ||
                auraLp.gravity != (Gravity.TOP or Gravity.START)
            if (changed || forceUpdateAura) {
                auraLp.width = w
                auraLp.height = h
                auraLp.x = 0
                auraLp.y = 0
                auraLp.gravity = Gravity.TOP or Gravity.START
                try {
                    wm.updateViewLayout(aura, auraLp)
                } catch (_: Throwable) {
                }
                aura.requestLayout()
            }
        }

        val backdrop = backdropViewRef
        val backdropLp = backdropParamsRef
        if (backdrop != null && backdropLp != null) {
            if (backdropLp.width != w ||
                backdropLp.height != h ||
                backdropLp.x != 0 ||
                backdropLp.y != 0 ||
                backdropLp.gravity != (Gravity.TOP or Gravity.START)
            ) {
                backdropLp.width = w
                backdropLp.height = h
                backdropLp.x = 0
                backdropLp.y = 0
                backdropLp.gravity = Gravity.TOP or Gravity.START
                try {
                    wm.updateViewLayout(backdrop, backdropLp)
                } catch (_: Throwable) {
                }
            }
        }

        val dialog = bottomDialogRef
        if (dialog != null) {
            val density = (mainWindowContext ?: this).resources.displayMetrics.density
            val hPad = (18 * density).toInt()
            val vPad = (22 * density).toInt()
            val cardWidth = (w - hPad * 2).coerceAtLeast(240)
            dialog.window?.let { win ->
                if (win.attributes.width != cardWidth || win.attributes.y != vPad) {
                    win.setLayout(cardWidth, WindowManager.LayoutParams.WRAP_CONTENT)
                    win.attributes = win.attributes.apply { y = vPad }
                }
            }
        }
    }

    private fun attachOverlay() {
        val dm = getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
        displayManager = dm
        val defaultDisplay = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        val mainCtx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && defaultDisplay != null) {
            createDisplayContext(defaultDisplay)
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else {
            this
        }
        mainWindowContext = mainCtx
        val wm = mainCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm
        mainDisplayOn.value = isMainDisplayActive()

        val listener = object : android.hardware.display.DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {
                mainDisplayOn.value = isMainDisplayActive()
                syncMainOverlayBounds()
            }

            override fun onDisplayRemoved(displayId: Int) {
                mainDisplayOn.value = isMainDisplayActive()
                syncMainOverlayBounds()
            }

            override fun onDisplayChanged(displayId: Int) {
                val active = isMainDisplayActive()
                val switchedToMain = active && !mainDisplayOn.value
                mainDisplayOn.value = active
                if (active) {
                    syncMainOverlayBounds(forceUpdateAura = switchedToMain)
                }
            }
        }
        displayListener = listener
        dm.registerDisplayListener(listener, mainHandler)

        val metrics = wm.currentWindowMetrics
        val mainBounds = resolveMainDisplayBounds(wm)
        val cutoutRect = metrics.windowInsets.displayCutout?.boundingRects?.firstOrNull()
        val density = mainCtx.resources.displayMetrics.density
        val cutoutBottomPx = cutoutRect?.bottom?.takeIf { it > 0 } ?: (43 * density).toInt()
        val topOffsetPx = (6 * density).toInt()
        val activePillHeightDp = ((cutoutBottomPx - topOffsetPx) / density + 6f).coerceIn(38f, 48f)
        val cutoutWidthDp = if (cutoutRect != null && cutoutRect.width() < mainBounds.width() / 2) {
            (cutoutRect.width() / density).coerceIn(34f, 44f)
        } else {
            39f
        }

        val owner = StarshipOverlayOwner().also { it.start() }
        overlayOwner = owner

        val view = ComposeView(mainCtx).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                StarshipDynamicIsland(
                    cutoutWidthDp = cutoutWidthDp,
                    pillHeightDp = activePillHeightDp,
                    onVisibilityChange = { visible ->
                        val target = if (visible) View.VISIBLE else View.GONE
                        if (this.visibility != target) this.visibility = target
                    },
                    onLaunch = { pkg -> launchPackage(pkg) },
                    onStartVoice = { startVoiceCapture() },
                )
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topOffsetPx
            fitInsetsTypes = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }

        view.visibility = View.GONE
        wm.addView(view, params)
        composeView = view

        // Main Display #0 ephemeral frosted-glass priority banner overlay (bypasses Android DND)
        val mainBannerView = ComposeView(mainCtx).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                val activeBanner by StarshipBannerBus.current.collectAsState()
                val isMainActive by mainDisplayOn.collectAsState()
                val visible = activeBanner != null && isMainActive
                SideEffect {
                    val target = if (visible) View.VISIBLE else View.GONE
                    if (this.visibility != target) this.visibility = target
                }
                val dark = isNightMode(applicationContext.resources.configuration)
                StarshipBannerCard(
                    banner = if (isMainActive) activeBanner else null,
                    isDark = dark,
                    compact = false,
                    onDismiss = { StarshipBannerBus.dismissCurrent() },
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
        }
        val mainBannerParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = cutoutBottomPx + (10 * density).toInt()
            fitInsetsTypes = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        mainBannerView.visibility = View.GONE
        wm.addView(mainBannerView, mainBannerParams)
        bannerViewRef = mainBannerView

        // Paloma fullscreen non-touchable perimeter aura overlay (pinned to Display #0 WindowContext)
        val auraView = ComposeView(mainCtx).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                val pUi by de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state.collectAsState()
                val dark = isNightMode(applicationContext.resources.configuration)
                de.mm20.launcher2.ui.starship.paloma.PalomaPerimeterAura(
                    phase = pUi.phase,
                    amplitude = pUi.micAmplitude,
                    isDark = dark,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        val auraParams = WindowManager.LayoutParams(
            mainBounds.width().takeIf { it > 0 } ?: WindowManager.LayoutParams.MATCH_PARENT,
            mainBounds.height().takeIf { it > 0 } ?: WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            fitInsetsTypes = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        auraViewRef = auraView
        auraParamsRef = auraParams

        // Tap-to-unblur backdrop: added BEFORE auraView so the glowing perimeter border
        // renders cleanly IN FRONT OF the fullscreen blur on the main screen.
        val backdropView = View(mainCtx).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setOnClickListener {
                de.mm20.launcher2.ui.starship.paloma.PalomaHarness.releaseBackdropBlur()
            }
            visibility = View.GONE
        }
        val backdropParams = WindowManager.LayoutParams(
            mainBounds.width().takeIf { it > 0 } ?: WindowManager.LayoutParams.MATCH_PARENT,
            mainBounds.height().takeIf { it > 0 } ?: WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_BLUR_BEHIND,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                blurBehindRadius = (24 * density).toInt()
            }
        }
        backdropViewRef = backdropView
        backdropParamsRef = backdropParams
        wm.addView(backdropView, backdropParams)

        auraView.visibility = View.GONE
        wm.addView(auraView, auraParams)

        // Paloma bottom frosted reply card hosted in a lightweight overlay Dialog so Android 12+
        // Window.setBackgroundBlurRadius gives the card its OWN hardware frosted-glass blur
        // independent of the fullscreen backdrop blur.
        val bottomDialog = android.app.Dialog(mainCtx, android.R.style.Theme_Translucent_NoTitleBar).apply {
            setCancelable(false)
            window?.apply {
                setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                addFlags(
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                )
                navigationBarColor = android.graphics.Color.TRANSPARENT
                statusBarColor = android.graphics.Color.TRANSPARENT
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setDecorFitsSystemWindows(false)
                }
                setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                val hPad = (18 * density).toInt()
                val vPad = (22 * density).toInt()
                val cardWidth = (mainBounds.width() - hPad * 2).coerceAtLeast(240)
                setLayout(cardWidth, WindowManager.LayoutParams.WRAP_CONTENT)
                attributes = attributes.apply {
                    y = vPad
                }
                val cardOutline = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 22f * density
                    setColor(android.graphics.Color.TRANSPARENT)
                }
                setBackgroundDrawable(cardOutline)
            }
        }
        bottomDialogRef = bottomDialog
        val bottomView = ComposeView(mainCtx).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                val pUi by de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state.collectAsState()
                val dark = isNightMode(applicationContext.resources.configuration)

                de.mm20.launcher2.ui.starship.paloma.PalomaBottomOverlayCard(
                    ui = pUi,
                    isDark = dark,
                    onOpenFullApp = {
                        de.mm20.launcher2.ui.starship.paloma.PalomaHarness.dismissOverlay(this@StarshipShellService)
                        startActivity(
                            Intent(
                                this@StarshipShellService,
                                de.mm20.launcher2.ui.starship.paloma.PalomaChatActivity::class.java,
                            ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                        )
                    },
                    onDismiss = {
                        de.mm20.launcher2.ui.starship.paloma.MonolithSpeechService.stopCapture()
                        de.mm20.launcher2.ui.starship.paloma.PalomaHarness.dismissOverlay(this@StarshipShellService)
                    },
                )
            }
        }
        bottomDialog.setContentView(bottomView)
        bottomDialog.window?.decorView?.let { decor ->
            decor.setViewTreeLifecycleOwner(owner)
            decor.setViewTreeViewModelStoreOwner(owner)
            decor.setViewTreeSavedStateRegistryOwner(owner)
        }

        // Drive aura, backdrop blur, and bottomDialog directly from (PalomaHarness.state, mainDisplayOn)
        // on the Main thread so Display #0 overlays never activate while folded on Display #1 and always
        // refresh their WindowManager bounds from Display #0 maximumWindowMetrics before showing.
        serviceScope.launch(Dispatchers.Main) {
            var lastBlur: Boolean? = null
            var lastAura: Boolean? = null
            var lastBlurRadius = -1
            combine(
                de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state,
                mainDisplayOn,
            ) { pUi, mainOn -> pUi to mainOn }.collect { (pUi, mainOn) ->
                val activeMain = mainOn && isMainDisplayActive()
                val controlling = pUi.phase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.ControllingPhone
                val auraPhase = pUi.phase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.Listening ||
                    pUi.phase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.Thinking ||
                    pUi.phase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.Streaming ||
                    controlling
                val wantAura = activeMain && pUi.overlayVisible && auraPhase
                val wantBlur = activeMain && pUi.overlayVisible && !controlling && pUi.backdropBlurEnabled
                val wantBottom = activeMain && pUi.overlayVisible
                val keepAwake = activeMain && (pUi.overlayVisible || controlling)

                val curKeepAwake = (params.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
                if (keepAwake != curKeepAwake) {
                    if (keepAwake) {
                        params.flags = params.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    } else {
                        params.flags = params.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
                    }
                    try {
                        wm.updateViewLayout(view, params)
                    } catch (_: Throwable) {
                    }
                }

                if (wantAura != lastAura) {
                    lastAura = wantAura
                    if (wantAura) {
                        syncMainOverlayBounds(forceUpdateAura = true)
                        auraView.visibility = View.VISIBLE
                        auraView.requestLayout()
                    } else {
                        auraView.visibility = View.GONE
                    }
                }

                android.util.Log.d(
                    "PalomaBlur",
                    "phase=${pUi.phase} overlay=${pUi.overlayVisible} mainOn=$activeMain blurEnabled=${pUi.backdropBlurEnabled} -> wantBlur=$wantBlur wantAura=$wantAura"
                )
                if (wantBlur != lastBlur) {
                    lastBlur = wantBlur
                    if (wantBlur) {
                        syncMainOverlayBounds()
                        backdropParams.flags = backdropParams.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            backdropParams.blurBehindRadius = (24 * density).toInt()
                        }
                        backdropView.visibility = View.VISIBLE
                    } else {
                        backdropParams.flags = backdropParams.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            backdropParams.blurBehindRadius = 0
                        }
                        backdropView.visibility = View.GONE
                    }
                    try {
                        wm.updateViewLayout(backdropView, backdropParams)
                    } catch (t: Throwable) {
                        android.util.Log.e("PalomaBlur", "updateViewLayout failed", t)
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val targetBlur = if (wantBottom && !controlling) (24 * density).toInt() else 0
                    if (targetBlur != lastBlurRadius) {
                        lastBlurRadius = targetBlur
                        bottomDialog.window?.setBackgroundBlurRadius(targetBlur)
                    }
                }
                if (wantBottom) {
                    syncMainOverlayBounds()
                    if (!bottomDialog.isShowing) {
                        try { bottomDialog.show() } catch (_: Throwable) {}
                    }
                } else {
                    if (bottomDialog.isShowing) {
                        try { bottomDialog.dismiss() } catch (_: Throwable) {}
                    }
                }
            }
        }

        // External cover screen (Display #1) bottom-left Dynamic Island pill next to the cameras
        // so Paloma stays visible & animated even when Chrome/other apps occupy the top half.
        try {
            val coverDisplay = dm.displays.firstOrNull { it.displayId != android.view.Display.DEFAULT_DISPLAY }
            if (coverDisplay != null) {
                val coverCtx = createDisplayContext(coverDisplay)
                val coverWm = coverCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                coverWindowManager = coverWm
                val coverIslandView = ComposeView(coverCtx).apply {
                    setViewTreeLifecycleOwner(owner)
                    setViewTreeViewModelStoreOwner(owner)
                    setViewTreeSavedStateRegistryOwner(owner)
                    setContent {
                        val pUi by de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state.collectAsState()
                        val notifRepo = remember {
                            try {
                                org.koin.core.context.GlobalContext.getOrNull()
                                    ?.get<de.mm20.launcher2.notifications.NotificationRepository>()
                            } catch (_: Throwable) {
                                null
                            }
                        }
                        val activeNotifs by remember(notifRepo) {
                            notifRepo?.notifications ?: kotlinx.coroutines.flow.flowOf(emptyList())
                        }.collectAsState(initial = emptyList())
                        val fujiCoverNotif = remember(activeNotifs) {
                            activeNotifs.firstOrNull { n ->
                                n.packageName == "md.thomas.fujibridge" &&
                                    (n.extras.getBoolean("fuji_active", false) || !n.isClearable)
                            }
                        }
                        // Show the bottom-left cover Dynamic Island pill during ControllingPhone
                        // OR while Fuji Bridge is actively importing in the background.
                        val showPalomaCover = pUi.phase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.ControllingPhone
                        val showCoverIsland = showPalomaCover || fujiCoverNotif != null
                        SideEffect {
                            val target = if (showCoverIsland) View.VISIBLE else View.GONE
                            if (this.visibility != target) this.visibility = target
                        }
                        if (showPalomaCover) {
                            val label = pUi.latestProseBanner.ifBlank { "Controlling phone…" }
                            Row(
                                modifier = Modifier
                                    .padding(start = 10.dp, bottom = 10.dp)
                                    .widthIn(min = 132.dp, max = 186.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color(0xEE111113))
                                    .clickable {
                                        de.mm20.launcher2.ui.starship.paloma.MonolithSpeechService.stopCapture()
                                        de.mm20.launcher2.ui.starship.paloma.PalomaHarness.stopActiveRun()
                                    }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFFF59E0B)),
                                )
                                Text(
                                    text = label,
                                    color = Color(0xFFFAFAFA),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                            }
                        } else if (fujiCoverNotif != null) {
                            val idx = fujiCoverNotif.extras.getInt("fuji_index", 0)
                            val cnt = fujiCoverNotif.extras.getInt("fuji_count", 0)
                            val mbps = fujiCoverNotif.extras.getDouble("fuji_speed_mbps", 0.0)
                            val coverLabel = if (cnt > 0) {
                                String.format("Fuji %d/%d · %.1f MB/s", idx, cnt, mbps)
                            } else {
                                fujiCoverNotif.text ?: "Fuji importing…"
                            }
                            Row(
                                modifier = Modifier
                                    .padding(start = 10.dp, bottom = 10.dp)
                                    .widthIn(min = 132.dp, max = 196.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color(0xEE000000))
                                    .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(999.dp))
                                    .clickable {
                                        try {
                                            fujiCoverNotif.contentIntent?.send()
                                        } catch (_: Throwable) {
                                            launchPackage("md.thomas.fujibridge")
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF199E70)),
                                )
                                Text(
                                    text = coverLabel,
                                    color = Color(0xFFFAFAFA),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                            }
                        }
                    }
                }
                val coverParams = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.BOTTOM or Gravity.START
                    fitInsetsTypes = 0
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    }
                }
                coverIslandView.visibility = View.GONE
                coverWm.addView(coverIslandView, coverParams)
                coverIslandViewRef = coverIslandView

                // External cover screen (Display #1) top-anchored priority banner (clears bottom-right cameras)
                val coverDensity = coverCtx.resources.displayMetrics.density
                val coverBannerView = ComposeView(coverCtx).apply {
                    setViewTreeLifecycleOwner(owner)
                    setViewTreeViewModelStoreOwner(owner)
                    setViewTreeSavedStateRegistryOwner(owner)
                    setContent {
                        val activeBanner by StarshipBannerBus.current.collectAsState()
                        val isMainActive by mainDisplayOn.collectAsState()
                        val visible = activeBanner != null && !isMainActive
                        SideEffect {
                            val target = if (visible) View.VISIBLE else View.GONE
                            if (this.visibility != target) this.visibility = target
                        }
                        val dark = isNightMode(applicationContext.resources.configuration)
                        StarshipBannerCard(
                            banner = if (!isMainActive) activeBanner else null,
                            isDark = dark,
                            compact = true,
                            onDismiss = { StarshipBannerBus.dismissCurrent() },
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                    }
                }
                val coverBannerParams = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = (10 * coverDensity).toInt()
                    fitInsetsTypes = 0
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    }
                }
                coverBannerView.visibility = View.GONE
                coverWm.addView(coverBannerView, coverBannerParams)
                coverBannerViewRef = coverBannerView
            }
        } catch (t: Throwable) {
            android.util.Log.w("StarshipShell", "Cover Display #1 island attach skipped: ${t.message}")
        }
    }

    private fun launchPackage(pkg: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    companion object {
        const val ACTION_SYNC_WALLPAPER = "de.mm20.launcher2.STARSHIP_SYNC_WALLPAPER"
        const val ACTION_VOICE_AGENT = "de.mm20.launcher2.MONOLITH_VOICE_AGENT"
        const val ACTION_PALOMA_PREWARM = "de.mm20.launcher2.PALOMA_PREWARM"
        private const val CHANNEL_ID = "starship_shell"
        private const val NOTIF_ID = 4301
    }
}

@Composable
private fun StarshipDynamicIsland(
    cutoutWidthDp: Float,
    pillHeightDp: Float,
    onVisibilityChange: (Boolean) -> Unit,
    onLaunch: (String) -> Unit,
    onStartVoice: () -> Unit,
) {
    val media by StarshipLiveState.media.collectAsState()
    val agent by StarshipLiveState.agent.collectAsState()
    val palomaUi by de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val notifRepo = remember {
        try {
            org.koin.core.context.GlobalContext.getOrNull()
                ?.get<de.mm20.launcher2.notifications.NotificationRepository>()
        } catch (_: Throwable) {
            null
        }
    }
    val activeNotifs by remember(notifRepo) {
        notifRepo?.notifications ?: kotlinx.coroutines.flow.flowOf(emptyList())
    }.collectAsState(initial = emptyList())
    var dismissedOrbKey by remember { mutableStateOf<String?>(null) }
    val orbApprovalNotif = remember(activeNotifs, dismissedOrbKey) {
        activeNotifs.firstOrNull { n ->
            val pkg = n.packageName
            val isOrb = pkg.startsWith("sh.sandboxed.dashboard")
            val combined = "${n.title.orEmpty()} ${n.text.orEmpty()}".lowercase()
            val isApproval = combined.contains("approv") ||
                combined.contains("secret") ||
                combined.contains("pending") ||
                combined.contains("confirm")
            isOrb && isApproval && n.key != dismissedOrbKey
        }
    }
    val fujiNotif = remember(activeNotifs) {
        activeNotifs.firstOrNull { n ->
            n.packageName == "md.thomas.fujibridge" &&
                (n.extras.getBoolean("fuji_active", false) || !n.isClearable)
        }
    }
    var expanded by remember { mutableStateOf(false) }

    val palomaControlling = palomaUi.phase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.ControllingPhone
    val agentActive = agent.phase != AgentPhase.Idle
    val isExpanded = expanded || agentActive
    val visible = palomaControlling || orbApprovalNotif != null || fujiNotif != null || isExpanded || media != null
    LaunchedEffect(visible) { onVisibilityChange(visible) }
    if (!visible) return

    if (orbApprovalNotif != null && !palomaControlling) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0xFF000000))
                .border(1.dp, Color(0xFFE0A96D).copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.width(64.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFE0A96D)),
                )
                Text(
                    text = "SECRET",
                    color = Color(0xFFF4F4F5),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            Spacer(modifier = Modifier.width(34.dp))
            Row(
                modifier = Modifier.width(64.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                Text(
                    text = "OK",
                    color = Color(0xFF0B0B0E),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0xFFEAE5DC))
                        .clickable {
                            dismissedOrbKey = orbApprovalNotif.key
                            try {
                                val quickApprove = Intent("sh.sandboxed.dashboard.ACTION_QUICK_APPROVE").apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(quickApprove)
                            } catch (_: Throwable) {
                                onLaunch(orbApprovalNotif.packageName)
                            }
                        }
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = "×",
                    color = Color(0xFF9A9AA0),
                    fontSize = 14.sp,
                    modifier = Modifier
                        .clickable { dismissedOrbKey = orbApprovalNotif.key }
                        .padding(horizontal = 2.dp),
                )
            }
        }
        return
    }

    if (palomaControlling) {
        de.mm20.launcher2.ui.starship.paloma.PalomaDynamicIslandPill(
            ui = palomaUi,
            onToggleMute = { de.mm20.launcher2.ui.starship.paloma.PalomaHarness.toggleMute() },
            onStop = {
                de.mm20.launcher2.ui.starship.paloma.MonolithSpeechService.stopCapture()
                de.mm20.launcher2.ui.starship.paloma.PalomaHarness.stopActiveRun()
            },
            onExpand = { onStartVoice() },
        )
        return
    }

    if (fujiNotif != null && !agentActive) {
        FujiBridgeDynamicIslandPill(
            notif = fujiNotif,
            cutoutWidthDp = cutoutWidthDp,
            pillHeightDp = pillHeightDp,
            expanded = expanded,
            onToggleExpand = { expanded = !expanded },
            onOpen = {
                expanded = false
                try {
                    fujiNotif.contentIntent?.send()
                } catch (_: Throwable) {
                    onLaunch("md.thomas.fujibridge")
                }
            },
            onStop = {
                expanded = false
                val stopAct = fujiNotif.actions.firstOrNull {
                    it.title?.toString()?.contains("stop", ignoreCase = true) == true
                } ?: fujiNotif.actions.firstOrNull()
                try {
                    stopAct?.actionIntent?.send()
                } catch (_: Throwable) {
                    onLaunch("md.thomas.fujibridge")
                }
            },
        )
        return
    }

    val bg = Color(0xFF000000)
    val border = if (isExpanded) Color(0xFF242426) else Color.White.copy(alpha = 0.14f)
    val corner = if (isExpanded) 26.dp else (pillHeightDp / 2f).dp

    Box(
        modifier = Modifier
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                if (agentActive) {
                    StarshipLiveState.resetAgent()
                    expanded = false
                } else {
                    expanded = !expanded
                }
            }
            .padding(bottom = if (isExpanded) 0.dp else 10.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(corner))
                .background(bg)
                .border(1.dp, border, RoundedCornerShape(corner))
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMedium,
                    )
                )
                .then(
                    if (!isExpanded) {
                        Modifier
                            .height(pillHeightDp.dp)
                            .padding(horizontal = 14.dp)
                    } else {
                        Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                    }
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (!isExpanded) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF86AEE4)),
                    )
                    Spacer(modifier = Modifier.width(cutoutWidthDp.dp))
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF199E70)),
                    )
                }
            } else {
                Column(
                    modifier = Modifier.widthIn(min = 270.dp, max = 336.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Spacer(modifier = Modifier.height((pillHeightDp - 14f).coerceAtLeast(18f).dp))

                    if (agentActive) {
                        val dotColor = when (agent.phase) {
                            AgentPhase.Listening -> Color(0xFFE05D5D)
                            AgentPhase.Thinking -> Color(0xFFC98500)
                            else -> Color(0xFF199E70)
                        }
                        val statusLabel = when (agent.phase) {
                            AgentPhase.Listening -> "PALOMA · LISTENING"
                            AgentPhase.Thinking -> "PALOMA · THINKING"
                            AgentPhase.Replying -> agent.actionTaken?.let { "PALOMA · $it" } ?: "PALOMA"
                            AgentPhase.Idle -> "PALOMA"
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(dotColor),
                            )
                            Text(
                                text = statusLabel.uppercase(),
                                color = Color(0xFF8E8E93),
                                fontSize = 10.sp,
                                letterSpacing = 0.8.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        if (agent.transcript.isNotEmpty()) {
                            Text(
                                text = agent.transcript,
                                color = Color(0xFF8E8E93),
                                fontSize = 12.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (agent.reply.isNotEmpty()) {
                            Text(
                                text = agent.reply,
                                color = Color(0xFFF4F4F5),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            IslandPillBtn("Speak", Modifier.weight(1f)) { onStartVoice() }
                            IslandPillBtn("Dismiss", Modifier.weight(1f)) {
                                StarshipLiveState.resetAgent()
                                expanded = false
                            }
                        }
                    } else {
                        media?.let { m ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = m.title,
                                        color = Color(0xFFF4F4F5),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (m.artist.isNotEmpty()) {
                                        Text(
                                            text = m.artist,
                                            color = Color(0xFF8E8E93),
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Text(
                                    text = "⏸",
                                    color = Color(0xFFF4F4F5),
                                    fontSize = 16.sp,
                                    modifier = Modifier.clickable {
                                        m.controller?.transportControls?.pause()
                                        expanded = false
                                    },
                                )
                                Text(
                                    text = "⏭",
                                    color = Color(0xFF8E8E93),
                                    fontSize = 16.sp,
                                    modifier = Modifier.clickable {
                                        m.controller?.transportControls?.skipToNext()
                                    },
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            IslandPillBtn("Ask Paloma", Modifier.weight(1f)) { onStartVoice() }
                            IslandPillBtn("Scribe", Modifier.weight(1f)) {
                                expanded = false
                                onLaunch("md.th0rgal.orbvoice")
                            }
                            IslandPillBtn("SideSystem", Modifier.weight(1f)) {
                                expanded = false
                                onLaunch("md.thomas.sidesystem")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FujiBridgeDynamicIslandPill(
    notif: de.mm20.launcher2.notifications.Notification,
    cutoutWidthDp: Float,
    pillHeightDp: Float,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onOpen: () -> Unit,
    onStop: () -> Unit,
) {
    val idx = notif.extras.getInt("fuji_index", 0)
    val cnt = notif.extras.getInt("fuji_count", 0)
    val extraFrac = notif.extras.getFloat("fuji_fraction", -1f)
    val fraction = when {
        extraFrac >= 0f -> extraFrac.coerceIn(0f, 1f)
        notif.progress != null && notif.progressMax != null && notif.progressMax!! > 0 ->
            (notif.progress!!.toFloat() / notif.progressMax!!.toFloat()).coerceIn(0f, 1f)
        cnt > 0 -> (idx.toFloat() / cnt.toFloat()).coerceIn(0f, 1f)
        else -> 0f
    }
    val speedMbps = notif.extras.getDouble("fuji_speed_mbps", 0.0)
    val fileName = notif.extras.getString("fuji_file").orEmpty()
    val phase = notif.extras.getString("fuji_phase").orEmpty().ifBlank { notif.text ?: "Importing…" }
    val transport = notif.extras.getString("fuji_transport").orEmpty().ifBlank { "Wi-Fi" }
    val counterLabel = if (cnt > 0) "$idx/$cnt" else "…"

    val corner = if (expanded) 24.dp else 22.dp
    val borderColor = if (expanded) Color(0xFF2B2B2D) else Color.White.copy(alpha = 0.16f)

    Box(
        modifier = Modifier
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onToggleExpand,
            )
            .padding(bottom = if (expanded) 0.dp else 8.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .clip(RoundedCornerShape(corner))
                .background(Color(0xFF000000))
                .border(1.dp, borderColor, RoundedCornerShape(corner))
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMedium,
                    )
                )
                .padding(horizontal = 12.dp, vertical = if (expanded) 10.dp else 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!expanded) {
                Row(
                    modifier = Modifier.height((pillHeightDp - 8f).coerceIn(28f, 36f).dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.width(56.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF199E70)),
                        )
                        Text(
                            text = "FUJI",
                            color = Color(0xFFF4F4F5),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                    Spacer(modifier = Modifier.width((cutoutWidthDp + 4f).dp))
                    Row(
                        modifier = Modifier.width(56.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.End,
                    ) {
                        Text(
                            text = counterLabel,
                            color = Color(0xFF86AEE4),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .padding(top = 1.dp, bottom = 3.dp)
                        .width((112f + cutoutWidthDp + 4f).dp)
                        .height(2.5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.14f)),
                ) {
                    if (fraction > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .height(2.5.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color(0xFF86AEE4)),
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier.widthIn(min = 264.dp, max = 324.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Spacer(modifier = Modifier.height((pillHeightDp - 14f).coerceAtLeast(18f).dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF199E70)),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "FUJI BRIDGE · ${transport.uppercase()}",
                            color = Color(0xFF9A9A98),
                            fontSize = 10.sp,
                            letterSpacing = 0.7.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        if (cnt > 0) {
                            Text(
                                text = "$idx / $cnt",
                                color = Color(0xFF86AEE4),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (fileName.isNotEmpty()) fileName else phase,
                            color = Color(0xFFF4F4F5),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (speedMbps > 0.05) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = String.format("%.1f MB/s", speedMbps),
                                color = Color(0xFF9A9A98),
                                fontSize = 11.sp,
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(0xFF242426)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(if (fraction > 0f) fraction else 0.15f)
                                .height(4.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color(0xFF86AEE4)),
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IslandPillBtn("Open", Modifier.weight(1f), onOpen)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF2A1616))
                                .border(1.dp, Color(0xFFE05D5D).copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                .clickable(onClick = onStop),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Stop",
                                color = Color(0xFFE05D5D),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IslandPillBtn(label: String, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF141414))
            .border(1.dp, Color(0xFF242426), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = Color(0xFFF4F4F5),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
