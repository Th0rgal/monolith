package de.mm20.launcher2.ui.starship

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
    private var windowManager: WindowManager? = null
    private var composeView: ComposeView? = null
    private var overlayOwner: StarshipOverlayOwner? = null
    private var mediaManager: MediaSessionManager? = null
    private var connectivityManager: ConnectivityManager? = null
    private var wifiSignalCallback: ConnectivityManager.NetworkCallback? = null
    private var islandReceiver: BroadcastReceiver? = null
    private var displayManager: android.hardware.display.DisplayManager? = null
    private var displayListener: android.hardware.display.DisplayManager.DisplayListener? = null
    private var lastAppliedDark: Boolean? = null

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        syncMedia(list)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        runCatching {
            de.mm20.launcher2.ui.starship.relay.RelayStore.init(this)
        }.onFailure {
            android.util.Log.e("StarshipShell", "RelayStore.init failed (non-fatal)", it)
        }
        de.mm20.launcher2.notifications.NotificationService.onRawNotificationPosted = { ctx, sbn ->
            de.mm20.launcher2.ui.starship.relay.RelayNotificationIngestor.onNotificationPosted(ctx, sbn)
        }
        startForegroundNotification()
        de.mm20.launcher2.ui.starship.paloma.PalomaHarness.loadPrefs(this)
        de.mm20.launcher2.ui.starship.paloma.PalomaVoiceprint.prepare(this)
        serviceScope.launch(Dispatchers.Main) {
            // Voice interruption: only while she speaks, only for the learned voice.
            de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state
                .map { it.isSpeaking && it.voiceInterruptEnabled && !it.isMuted && !it.externalAgent }
                .distinctUntilChanged()
                .collect { watch ->
                    if (watch) {
                        de.mm20.launcher2.ui.starship.paloma.MonolithSpeechService.startInterruptMonitor(this@StarshipShellService) { preRoll ->
                            mainHandler.post {
                                if (de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state.value.isSpeaking) {
                                    de.mm20.launcher2.ui.starship.paloma.PalomaHarness.interruptRun()
                                    startPalomaVoiceCapture(preRoll = preRoll)
                                }
                            }
                        }
                    } else {
                        de.mm20.launcher2.ui.starship.paloma.MonolithSpeechService.stopInterruptMonitor()
                    }
                }
        }
        de.mm20.launcher2.ui.starship.paloma.PalomaHarness.onRequestAutoListen = {
            mainHandler.post {
                val st = de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state.value
                if (st.autoListenMode != de.mm20.launcher2.ui.starship.paloma.PalomaAutoListenMode.Off && !st.isMuted && !st.externalAgent &&
                    st.overlayVisible && !st.isSpeaking &&
                    st.phase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.Idle
                ) {
                    startPalomaVoiceCapture(isAutoListen = true)
                }
            }
        }
        de.mm20.launcher2.ui.starship.paloma.PalomaAgentMcpServer.ensureStarted(this)
        runCatching { de.mm20.launcher2.ui.starship.relay.RelayMobilePeerServer.ensureStarted(this) }
            .onFailure { android.util.Log.e("StarshipShell", "RelayMobilePeerServer.ensureStarted failed", it) }
        runCatching { setupMediaObserver() }.onFailure { android.util.Log.e("StarshipShell", "setupMediaObserver failed", it) }
        runCatching { setupWifiSignalSync() }.onFailure { android.util.Log.e("StarshipShell", "setupWifiSignalSync failed", it) }
        runCatching { setupIslandApiReceiver() }.onFailure { android.util.Log.e("StarshipShell", "setupIslandApiReceiver failed", it) }
        if (Settings.canDrawOverlays(this)) {
            runCatching { attachOverlay() }.onFailure { android.util.Log.e("StarshipShell", "attachOverlay failed", it) }
        }
        runCatching { syncWallpaperForMode(isNightMode(resources.configuration)) }
            .onFailure { android.util.Log.e("StarshipShell", "syncWallpaperForMode failed", it) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        syncWallpaperForMode(isNightMode(newConfig))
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
                    de.mm20.launcher2.ui.starship.paloma.PalomaHarness.prepareQuickModeSession(this)
                    de.mm20.launcher2.ui.starship.paloma.PalomaHarness.submitPrompt(this, injected, showOverlay = true, speak = true)
                } else {
                    val pState = de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state.value
                    val curPhase = pState.phase
                    val runActive = de.mm20.launcher2.ui.starship.paloma.PalomaHarness.isRunActive()
                    val nowMs = android.os.SystemClock.elapsedRealtime()
                    when (de.mm20.launcher2.ui.starship.paloma.palomaKeyAction(
                        phase = curPhase,
                        runActive = runActive,
                        isSpeaking = pState.isSpeaking,
                        externalAgent = pState.externalAgent,
                        msSinceListenStart = nowMs - lastVoiceStartMs,
                    )) {
                        // Hardware key bounce right after the mic opened
                        de.mm20.launcher2.ui.starship.paloma.PalomaKeyAction.Ignore -> Unit
                        de.mm20.launcher2.ui.starship.paloma.PalomaKeyAction.Listen -> startPalomaVoiceCapture(isAutoListen = false)
                        de.mm20.launcher2.ui.starship.paloma.PalomaKeyAction.FinishListening ->
                            if (!de.mm20.launcher2.ui.starship.paloma.PalomaHarness.confirmPendingUtterance(this)) {
                                de.mm20.launcher2.ui.starship.paloma.MonolithSpeechService.finishCapture()
                            }
                        de.mm20.launcher2.ui.starship.paloma.PalomaKeyAction.Interrupt -> {
                            de.mm20.launcher2.ui.starship.paloma.MonolithSpeechService.stopCapture()
                            de.mm20.launcher2.ui.starship.paloma.PalomaHarness.interruptRun()
                        }
                        de.mm20.launcher2.ui.starship.paloma.PalomaKeyAction.StopExternalAgent -> {
                            de.mm20.launcher2.ui.starship.paloma.MonolithSpeechService.stopCapture()
                            de.mm20.launcher2.ui.starship.paloma.PalomaHarness.stopActiveRun()
                        }
                    }
                }
            }
        }
        return START_STICKY
    }

    /**
     * Opens the mic. [isAutoListen] means Paloma opened it herself: what she hears is then checked
     * (voice, then meaning) before she answers, and she keeps listening until [autoDeadlineMs].
     */
    private fun startPalomaVoiceCapture(
        isAutoListen: Boolean = false,
        preRoll: ByteArray? = null,
        autoDeadlineMs: Long = android.os.SystemClock.elapsedRealtime() + 20_000L,
    ) {
        val harness = de.mm20.launcher2.ui.starship.paloma.PalomaHarness
        val speech = de.mm20.launcher2.ui.starship.paloma.MonolithSpeechService
        lastVoiceStartMs = android.os.SystemClock.elapsedRealtime()
        harness.stopSpeaking()
        if (!isAutoListen) harness.prepareQuickModeSession(this)
        de.mm20.launcher2.ui.starship.paloma.PalomaConfig.prewarmConnections(this)
        // Keep her last line on screen: it is usually the question being answered.
        harness.updateListening(transcript = "Listening…", amplitude = 0.08f, preserveReply = true)
        speech.captureAndTranscribe(
            context = this,
            onAmplitude = { amp ->
                harness.updateListening(
                    transcript = harness.state.value.liveTranscript.ifBlank { "Listening…" },
                    amplitude = amp,
                    preserveReply = true,
                )
            },
            onPartialTranscript = { partial ->
                harness.updateListening(partial, harness.state.value.micAmplitude, preserveReply = true)
            },
            onUtterance = { text, voiced ->
                if (isAutoListen) {
                    harness.considerUtterance(this, text, voiced) {
                        mainHandler.post {
                            val st = harness.state.value
                            if (st.phase != de.mm20.launcher2.ui.starship.paloma.PalomaPhase.Listening || !st.overlayVisible) return@post
                            if (android.os.SystemClock.elapsedRealtime() < autoDeadlineMs) {
                                startPalomaVoiceCapture(isAutoListen = true, autoDeadlineMs = autoDeadlineMs)
                            } else {
                                harness.finishAutoListenTimeout()
                            }
                        }
                    }
                } else {
                    if (preRoll == null) de.mm20.launcher2.ui.starship.paloma.PalomaVoiceprint.learn(this, voiced)
                    harness.submitPrompt(this, text, showOverlay = true, speak = true)
                }
            },
            onError = { err ->
                android.util.Log.w("StarshipShell", "Paloma STT error (auto=$isAutoListen): $err")
                val heardNothing = err.isBlank() || err.contains("Didn't hear", ignoreCase = true)
                when {
                    heardNothing && (isAutoListen || (err.isNotBlank() && harness.state.value.streamingReply.isNotBlank())) ->
                        harness.finishAutoListenTimeout()
                    err.isBlank() -> harness.dismissOverlay(this)
                    else -> harness.showError(err)
                }
            },
            preRoll = preRoll,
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
        de.mm20.launcher2.ui.starship.paloma.PalomaHarness.onRequestAutoListen = null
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
        try {
            islandReceiver?.let { unregisterReceiver(it) }
        } catch (_: Throwable) {
        }
        islandReceiver = null
        try {
            displayListener?.let { displayManager?.unregisterDisplayListener(it) }
        } catch (_: Throwable) {
        }
        displayListener = null
        displayManager = null
        composeView?.let { v ->
            try {
                windowManager?.removeView(v)
            } catch (_: Throwable) {
            }
        }
        composeView = null
        overlayOwner?.stop()
        overlayOwner = null
        super.onDestroy()
    }

    private fun isNightMode(config: Configuration): Boolean {
        return (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    private fun syncWallpaperForMode(isDark: Boolean) {
        if (lastAppliedDark == isDark) return
        val fileName = if (isDark) "omarchnix-dark.jpg" else "omarchnix-light.jpg"
        val file = File("/sdcard/Pictures/OmarchnixWallpapers/$fileName")
        if (!file.exists()) return
        lastAppliedDark = isDark
        serviceScope.launch {
            try {
                // Main Home (FLAG_SYSTEM) + Main Lock (FLAG_LOCK): pre-framed at exact display size so
                // Recents (which drives the WM wallpaper offset itself) shows the same crop as Home.
                if (!CoverWallpaperPrefs.isMonolithLiveActive(this@StarshipShellService)) {
                    CoverWallpaperPrefs.applyMainStatic(this@StarshipShellService, isDark)
                }
                // Keep Motorola's external cover wallpaper synced using user's saved framing from CoverWallpaperConfigActivity
                try {
                    CoverWallpaperPrefs.renderAndApply(this@StarshipShellService, isDark, forceRegenerate = false)
                } catch (_: Throwable) {
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun setupIslandApiReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent != null) {
                    MonolithIslandRegistry.handleBroadcast(intent)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(MonolithIslandContract.ACTION_UPDATE)
            addAction(MonolithIslandContract.ACTION_DISMISS)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(receiver, filter)
        }
        islandReceiver = receiver
        serviceScope.launch {
            while (true) {
                kotlinx.coroutines.delay(2_000L)
                MonolithIslandRegistry.pruneExpired()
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
                    de.mm20.launcher2.ui.starship.relay.RelaySmsSync.onNetworkAvailable(this@StarshipShellService)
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
        // Channel importance is frozen once created, and the first version of this
        // channel ended up visible in the status bar. Drop it and use a fresh id so
        // IMPORTANCE_MIN actually applies (collapsed at the bottom, no status-bar icon).
        LEGACY_CHANNEL_IDS.forEach { nm.deleteNotificationChannel(it) }
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Monolith background service",
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = "Keeps the island, voice agent and wallpaper sync running. Silent."
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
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
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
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

    private fun attachOverlay() {
        val dm = getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
        displayManager = dm
        val mainDisplay = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        val mainOverlayCtx: Context = when {
            mainDisplay != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                createDisplayContext(mainDisplay).createWindowContext(
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    null,
                )
            }
            mainDisplay != null -> createDisplayContext(mainDisplay)
            else -> this
        }
        val wm = mainOverlayCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm

        fun resolveMainDisplayBounds(): android.graphics.Rect {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val b = wm.maximumWindowMetrics.bounds
                if (b.width() > 0 && b.height() > 0) return android.graphics.Rect(b)
            }
            val pt = android.graphics.Point()
            @Suppress("DEPRECATION")
            mainDisplay?.getRealSize(pt)
            return if (pt.x > 0 && pt.y > 0) {
                android.graphics.Rect(0, 0, pt.x, pt.y)
            } else {
                val m = mainOverlayCtx.resources.displayMetrics
                android.graphics.Rect(0, 0, m.widthPixels, m.heightPixels)
            }
        }

        val initialBounds = resolveMainDisplayBounds()
        val metrics = wm.currentWindowMetrics
        val cutoutRect = metrics.windowInsets.displayCutout?.boundingRects?.firstOrNull()
        val density = mainOverlayCtx.resources.displayMetrics.density
        val cutoutBottomDp = cutoutRect?.bottom?.takeIf { it > 0 }?.let { it / density } ?: 43.3f
        // Center the active pill directly over the physical punch-hole lens without overflowing
        // below cutoutBottomDp (on Razr 60 Ultra: cutoutBottom=43.3dp -> top=10.3dp, height=29dp).
        val topOffsetDp = (cutoutBottomDp - 33f).coerceIn(8f, 12f)
        val topOffsetPx = (topOffsetDp * density).toInt()
        val activePillHeightDp = (cutoutBottomDp - topOffsetDp - 4f).coerceIn(26f, 32f)
        val cutoutWidthDp = if (cutoutRect != null && cutoutRect.width() < initialBounds.width() / 2) {
            (cutoutRect.width() / density - 8f).coerceIn(26f, 34f)
        } else {
            30f
        }

        val owner = StarshipOverlayOwner().also { it.start() }
        overlayOwner = owner

        val islandCollapseSignal = kotlinx.coroutines.flow.MutableStateFlow(0L)
        val view = ComposeView(mainOverlayCtx).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setOnTouchListener { _, ev ->
                if (ev.action == android.view.MotionEvent.ACTION_OUTSIDE) {
                    islandCollapseSignal.value = System.nanoTime()
                }
                false
            }
            setContent {
                StarshipDynamicIsland(
                    cutoutWidthDp = cutoutWidthDp,
                    pillHeightDp = activePillHeightDp,
                    collapseSignal = islandCollapseSignal,
                    onVisibilityChange = { visible ->
                        val target = if (visible) View.VISIBLE else View.GONE
                        if (this.visibility != target) this.visibility = target
                    },
                    onLaunch = { pkg -> launchPackage(pkg) },
                    onStartVoice = { startVoiceCapture() },
                    onStartPalomaVoice = {
                        de.mm20.launcher2.ui.starship.paloma.MonolithSpeechService.stopCapture()
                        de.mm20.launcher2.ui.starship.paloma.PalomaHarness.stopSpeaking()
                        startPalomaVoiceCapture(isAutoListen = false)
                    },
                )
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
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
        composeView = view

        // Paloma fullscreen non-touchable perimeter aura overlay (pinned to Display.DEFAULT_DISPLAY
        // so Razr cover-screen Display #1 metrics never shrink the main-screen border).
        val auraView = ComposeView(mainOverlayCtx).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                val pUi by de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state.collectAsState()
                val dark = isNightMode(resources.configuration)
                de.mm20.launcher2.ui.starship.paloma.PalomaPerimeterAura(
                    phase = pUi.phase,
                    amplitude = pUi.micAmplitude,
                    isDark = dark,
                )
            }
        }
        val auraParams = WindowManager.LayoutParams(
            initialBounds.width(),
            initialBounds.height(),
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
        // Tap-to-unblur backdrop: added BEFORE auraView so the glowing perimeter border
        // renders cleanly IN FRONT OF the fullscreen blur on the main screen.
        val backdropView = View(mainOverlayCtx).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setOnClickListener {
                de.mm20.launcher2.ui.starship.paloma.PalomaHarness.releaseBackdropBlur()
            }
            visibility = View.GONE
        }
        val backdropParams = WindowManager.LayoutParams(
            initialBounds.width(),
            initialBounds.height(),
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
        wm.addView(backdropView, backdropParams)

        auraView.visibility = View.GONE
        wm.addView(auraView, auraParams)

        // Add Dynamic Island LAST so it always renders and receives touches ABOVE backdropView and auraView.
        wm.addView(view, params)

        // Paloma bottom frosted reply card hosted in a lightweight overlay Dialog so Android 12+
        // Window.setBackgroundBlurRadius gives the card its OWN hardware frosted-glass blur
        // independent of the fullscreen backdrop blur.
        val hPad = (18 * density).toInt()
        val vPad = (22 * density).toInt()
        val bottomDialog = android.app.Dialog(mainOverlayCtx, android.R.style.Theme_Translucent_NoTitleBar).apply {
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
                val cardWidth = (initialBounds.width() - hPad * 2).coerceAtLeast(240)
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

        fun syncMainOverlayBounds() {
            val b = resolveMainDisplayBounds()
            val w = b.width()
            val h = b.height()
            if (w <= 0 || h <= 0) return
            if (auraParams.width != w || auraParams.height != h) {
                auraParams.width = w
                auraParams.height = h
                auraParams.x = 0
                auraParams.y = 0
                try {
                    wm.updateViewLayout(auraView, auraParams)
                    auraView.requestLayout()
                } catch (_: Throwable) {
                }
            }
            if (backdropParams.width != w || backdropParams.height != h) {
                backdropParams.width = w
                backdropParams.height = h
                backdropParams.x = 0
                backdropParams.y = 0
                try {
                    wm.updateViewLayout(backdropView, backdropParams)
                } catch (_: Throwable) {
                }
            }
            val cardWidth = (w - hPad * 2).coerceAtLeast(240)
            bottomDialog.window?.let { win ->
                if (win.attributes.width != cardWidth) {
                    win.setLayout(cardWidth, WindowManager.LayoutParams.WRAP_CONTENT)
                }
            }
        }

        val listener = object : android.hardware.display.DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == android.view.Display.DEFAULT_DISPLAY) {
                    mainHandler.post { syncMainOverlayBounds() }
                }
            }
        }
        displayListener = listener
        dm.registerDisplayListener(listener, mainHandler)

        // Drive aura visibility + backdrop blur directly from PalomaHarness.state on the Main
        // thread (zero Compose lifecycle lag) so phone control or tap-to-unblur clears BLUR_BEHIND
        // in <1ms and the perimeter aura always resizes to the live main display bounds on show.
        serviceScope.launch(Dispatchers.Main) {
            var lastBlur: Boolean? = null
            var lastAuraVisible: Boolean? = null
            de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state.collect { pUi ->
                val controlling = pUi.phase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.ControllingPhone
                val wantBlur = pUi.overlayVisible && !controlling && pUi.backdropBlurEnabled
                val wantAura = pUi.overlayVisible &&
                    (pUi.phase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.Listening ||
                        pUi.phase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.Thinking ||
                        pUi.phase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.Streaming ||
                        pUi.phase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.ControllingPhone)
                // A finished conversation may stay on screen, but must not keep the display on.
                val keepAwake = controlling || pUi.isSpeaking || (pUi.overlayVisible && pUi.phase != de.mm20.launcher2.ui.starship.paloma.PalomaPhase.Idle)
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
                if (wantAura != lastAuraVisible) {
                    lastAuraVisible = wantAura
                    if (wantAura) {
                        syncMainOverlayBounds()
                        auraView.visibility = View.VISIBLE
                        try {
                            wm.updateViewLayout(auraView, auraParams)
                            auraView.requestLayout()
                        } catch (_: Throwable) {
                        }
                    } else {
                        auraView.visibility = View.GONE
                    }
                }
                android.util.Log.d("PalomaBlur", "phase=${pUi.phase} overlay=${pUi.overlayVisible} blurEnabled=${pUi.backdropBlurEnabled} -> wantBlur=$wantBlur wantAura=$wantAura aura=${auraParams.width}x${auraParams.height}")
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
            }
        }
        val bottomView = ComposeView(mainOverlayCtx).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                val pUi by de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state.collectAsState()
                val dark = isNightMode(resources.configuration)
                val show = pUi.overlayVisible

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

        // Drive bottomDialog visibility + independent card-local blur directly on Main thread
        serviceScope.launch(Dispatchers.Main) {
            var lastBlurRadius = -1
            de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state.collect { pUi ->
                val show = pUi.overlayVisible
                val controlling = pUi.phase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.ControllingPhone
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val targetBlur = if (show && !controlling) (24 * density).toInt() else 0
                    if (targetBlur != lastBlurRadius) {
                        lastBlurRadius = targetBlur
                        bottomDialog.window?.setBackgroundBlurRadius(targetBlur)
                    }
                }
                if (show) {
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
            val dm = getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
            val coverDisplay = dm.displays.firstOrNull { it.displayId != android.view.Display.DEFAULT_DISPLAY }
            if (coverDisplay != null) {
                val coverCtx = createDisplayContext(coverDisplay)
                val coverWm = coverCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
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
                        val broadcastIslandItems by MonolithIslandRegistry.broadcastItems.collectAsState()
                        val apiCoverItem = remember(broadcastIslandItems, activeNotifs) {
                            MonolithIslandRegistry.resolveTopActivity(broadcastIslandItems, activeNotifs)
                        }
                        // Show the bottom-left cover Dynamic Island pill during ControllingPhone,
                        // an external Monolith Island API activity (e.g. Scribe), OR Fuji Bridge.
                        val showPalomaCover = pUi.phase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.ControllingPhone
                        val showCoverIsland = showPalomaCover || apiCoverItem != null || fujiCoverNotif != null
                        SideEffect {
                            val target = if (showCoverIsland) View.VISIBLE else View.GONE
                            if (this.visibility != target) this.visibility = target
                        }
                        if (showPalomaCover) {
                            val label = pUi.narration.ifBlank { pUi.activeStepLabel }.ifBlank { "Controlling phone…" }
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
                        } else if (apiCoverItem != null) {
                            UnifiedCoverIslandPill(
                                item = apiCoverItem,
                                onOpen = {
                                    try {
                                        apiCoverItem.contentIntent?.send()
                                            ?: apiCoverItem.packageName.takeIf { it.isNotBlank() }?.let { launchPackage(it) }
                                    } catch (_: Throwable) {
                                        apiCoverItem.packageName.takeIf { it.isNotBlank() }?.let { launchPackage(it) }
                                    }
                                },
                            )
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
        private const val CHANNEL_ID = "monolith_background"
        private val LEGACY_CHANNEL_IDS = listOf("starship_shell")
        private const val NOTIF_ID = 4301
    }
}

@Composable
private fun StarshipDynamicIsland(
    cutoutWidthDp: Float,
    pillHeightDp: Float,
    collapseSignal: kotlinx.coroutines.flow.StateFlow<Long>,
    onVisibilityChange: (Boolean) -> Unit,
    onLaunch: (String) -> Unit,
    onStartVoice: () -> Unit,
    onStartPalomaVoice: () -> Unit,
) {
    val media by StarshipLiveState.media.collectAsState()
    val agent by StarshipLiveState.agent.collectAsState()
    val palomaUi by de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state.collectAsState()
    val collapseTick by collapseSignal.collectAsState()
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
    val broadcastIslandItems by MonolithIslandRegistry.broadcastItems.collectAsState()
    val apiIslandItem = remember(broadcastIslandItems, activeNotifs) {
        MonolithIslandRegistry.resolveTopActivity(broadcastIslandItems, activeNotifs)
    }
    var expanded by remember { mutableStateOf(false) }
    var palomaExpanded by remember { mutableStateOf(false) }

    val palomaActive = palomaUi.overlayVisible ||
        palomaUi.phase != de.mm20.launcher2.ui.starship.paloma.PalomaPhase.Idle ||
        palomaUi.isSpeaking
    val agentActive = agent.phase != AgentPhase.Idle
    val isExpanded = expanded || agentActive
    // Stay completely invisible (camera-only) at rest and during passive media playback;
    // appear across the entire Paloma voice session, Orb approval, Island API, Fuji import, or agent.
    val visible = palomaActive || orbApprovalNotif != null || apiIslandItem != null || fujiNotif != null || isExpanded
    LaunchedEffect(visible) { onVisibilityChange(visible) }
    LaunchedEffect(apiIslandItem?.id) {
        if (apiIslandItem == null) expanded = false
    }
    LaunchedEffect(palomaActive) {
        if (!palomaActive) palomaExpanded = false
    }
    LaunchedEffect(collapseTick) {
        if (collapseTick != 0L) {
            palomaExpanded = false
            expanded = false
        }
    }
    if (!visible) return

    if (orbApprovalNotif != null && !palomaActive) {
        Row(
            modifier = Modifier
                .height(pillHeightDp.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0xFF000000))
                .border(1.dp, Color(0xFFE0A96D).copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                .padding(horizontal = 10.dp),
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
            Spacer(modifier = Modifier.width(cutoutWidthDp.dp))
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

    if (palomaActive) {
        de.mm20.launcher2.ui.starship.paloma.PalomaDynamicIslandPill(
            ui = palomaUi,
            cutoutWidthDp = cutoutWidthDp,
            pillHeightDp = pillHeightDp,
            expanded = palomaExpanded,
            onToggleExpand = { palomaExpanded = !palomaExpanded },
            onCollapse = { palomaExpanded = false },
            onListenNow = {
                palomaExpanded = false
                if (palomaUi.phase == de.mm20.launcher2.ui.starship.paloma.PalomaPhase.Listening) {
                    if (!de.mm20.launcher2.ui.starship.paloma.PalomaHarness.confirmPendingUtterance(context)) {
                        de.mm20.launcher2.ui.starship.paloma.MonolithSpeechService.finishCapture()
                    }
                } else {
                    onStartPalomaVoice()
                }
            },
            onToggleAutoListen = {
                de.mm20.launcher2.ui.starship.paloma.PalomaHarness.cycleAutoListen(context)
            },
            onToggleVoiceFilter = {
                de.mm20.launcher2.ui.starship.paloma.PalomaHarness.toggleVoiceFilter(context)
            },
            onForgetVoice = {
                de.mm20.launcher2.ui.starship.paloma.PalomaVoiceprint.forget(context)
            },
            onToggleVoiceInterrupt = {
                de.mm20.launcher2.ui.starship.paloma.PalomaHarness.toggleVoiceInterrupt(context)
            },
            onCycleVerbosity = {
                de.mm20.launcher2.ui.starship.paloma.PalomaHarness.cycleVerbosity(context)
            },
            onToggleMute = {
                de.mm20.launcher2.ui.starship.paloma.PalomaHarness.toggleMute()
            },
            onToggleNarration = {
                de.mm20.launcher2.ui.starship.paloma.PalomaHarness.toggleNarration(context)
            },
            onOpenChat = {
                palomaExpanded = false
                try {
                    val chatIntent = Intent(
                        context,
                        de.mm20.launcher2.ui.starship.paloma.PalomaChatActivity::class.java,
                    ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                    context.startActivity(chatIntent)
                } catch (_: Throwable) {
                }
            },
            onStop = {
                palomaExpanded = false
                de.mm20.launcher2.ui.starship.paloma.MonolithSpeechService.stopCapture()
                de.mm20.launcher2.ui.starship.paloma.PalomaHarness.stopActiveRun()
            },
        )
        return
    }

    if (apiIslandItem != null && !agentActive) {
        UnifiedDynamicIslandPill(
            item = apiIslandItem,
            cutoutWidthDp = cutoutWidthDp,
            pillHeightDp = pillHeightDp,
            expanded = expanded,
            onToggleExpand = { expanded = !expanded },
            onOpen = {
                expanded = false
                try {
                    apiIslandItem.contentIntent?.send()
                        ?: apiIslandItem.packageName.takeIf { it.isNotBlank() }?.let { onLaunch(it) }
                } catch (_: Throwable) {
                    apiIslandItem.packageName.takeIf { it.isNotBlank() }?.let { onLaunch(it) }
                }
            },
            onStop = apiIslandItem.stopIntent?.let { stopPi ->
                {
                    expanded = false
                    try {
                        stopPi.send()
                    } catch (_: Throwable) {
                        apiIslandItem.packageName.takeIf { it.isNotBlank() }?.let { onLaunch(it) }
                    }
                }
            },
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
            },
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
                .padding(horizontal = 14.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.widthIn(min = 270.dp, max = 336.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Spacer(modifier = Modifier.height((pillHeightDp - 10f).coerceAtLeast(16f).dp))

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
                                onLaunch(MonolithDesign.resolvePackage(context, MonolithDesign.SCRIBE_PACKAGE))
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
            ),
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
                .padding(horizontal = 12.dp, vertical = if (expanded) 10.dp else 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!expanded) {
                Row(
                    modifier = Modifier.height((pillHeightDp - 6f).coerceIn(22f, 26f).dp),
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
