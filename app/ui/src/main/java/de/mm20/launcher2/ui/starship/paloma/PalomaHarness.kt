package de.mm20.launcher2.ui.starship.paloma

import android.content.Context
import de.mm20.launcher2.ui.starship.StarshipLiveState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

enum class PalomaPhase {
    Idle,
    Listening,
    Thinking,
    Streaming,
    ControllingPhone,
}

enum class PalomaVerbosity(val prefKey: String, val label: String) {
    Brief("brief", "Brief"),
    Normal("normal", "Normal"),
    Detailed("detailed", "Detailed");

    fun next(): PalomaVerbosity = when (this) {
        Brief -> Normal
        Normal -> Detailed
        Detailed -> Brief
    }

    companion object {
        fun fromPref(raw: String?): PalomaVerbosity = when (raw) {
            "brief" -> Brief
            "detailed" -> Detailed
            else -> Normal
        }
    }
}

data class PalomaToolTrace(
    val name: String,
    val summary: String,
)

data class PalomaMessage(
    val id: Long = System.nanoTime(),
    val role: String, // "user" | "assistant"
    val text: String,
    val tools: List<PalomaToolTrace> = emptyList(),
    val attachments: List<PalomaAttachment> = emptyList(),
    val timestampMs: Long = System.currentTimeMillis(),
)

data class PalomaUiState(
    val phase: PalomaPhase = PalomaPhase.Idle,
    val overlayVisible: Boolean = false,
    val liveTranscript: String = "",
    val streamingReply: String = "",
    val latestProseBanner: String = "",
    val activeStepLabel: String = "",
    val micAmplitude: Float = 0f,
    val isMuted: Boolean = false,
    val isSpeaking: Boolean = false,
    val autoListenEnabled: Boolean = false,
    val verbosity: PalomaVerbosity = PalomaVerbosity.Normal,
    val narrationEnabled: Boolean = true,
    val backdropBlurEnabled: Boolean = true,
    val messages: List<PalomaMessage> = emptyList(),
    val activeSessionId: String = "",
    val activeSessionTitle: String = PalomaSessionStore.DEFAULT_TITLE,
    val activeModel: String = PalomaModels.DEFAULT_MODEL,
    val sessions: List<PalomaSessionSummary> = emptyList(),
    /** True while an external agent (Paloma Android MCP server) is driving the phone. */
    val externalAgent: Boolean = false,
)

/**
 * Shared live state + minimal Pi-style streaming harness for Paloma.
 * Drives Voice Overlay, Dynamic Island Phone-Control mode, and PalomaChatActivity.
 */
object PalomaHarness {

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(PalomaUiState())
    val state = _state.asStateFlow()

    @Volatile
    private var activeJob: Job? = null
    private val runGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val activeHttpCall = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>(null)
    @Volatile
    private var archivedMessageCount: Int = 0
    @Volatile
    private var activeRunSpeaks: Boolean = true
    @Volatile
    private var sessionStore: PalomaSessionStore? = null
    @Volatile
    private var prefsLoaded: Boolean = false
    /** Registered by StarshipShellService to re-open the mic when Auto-Listen is enabled. */
    @Volatile
    var onRequestAutoListen: (() -> Unit)? = null

    private const val PREFS_NAME = "paloma_prefs"
    private const val KEY_AUTO_LISTEN = "auto_listen"
    private const val KEY_VERBOSITY = "voice_verbosity"
    private const val KEY_NARRATION = "voice_narration"

    fun loadPrefs(context: Context) {
        if (prefsLoaded) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val autoListen = prefs.getBoolean(KEY_AUTO_LISTEN, false)
        val verbosity = PalomaVerbosity.fromPref(prefs.getString(KEY_VERBOSITY, null))
        val narration = prefs.getBoolean(KEY_NARRATION, true)
        prefsLoaded = true
        _state.update {
            it.copy(
                autoListenEnabled = autoListen,
                verbosity = verbosity,
                narrationEnabled = narration,
            )
        }
    }

    fun toggleAutoListen(context: Context) {
        loadPrefs(context)
        val next = !_state.value.autoListenEnabled
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_LISTEN, next).apply()
        _state.update { it.copy(autoListenEnabled = next) }
    }

    fun cycleVerbosity(context: Context) {
        loadPrefs(context)
        setVerbosity(context, _state.value.verbosity.next())
    }

    fun setVerbosity(context: Context, verbosity: PalomaVerbosity) {
        loadPrefs(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_VERBOSITY, verbosity.prefKey).apply()
        _state.update { it.copy(verbosity = verbosity) }
    }

    fun toggleNarration(context: Context) {
        loadPrefs(context)
        val next = !_state.value.narrationEnabled
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_NARRATION, next).apply()
        _state.update { it.copy(narrationEnabled = next) }
    }

    private fun isRunCancelled(gen: Long): Boolean = runGeneration.get() != gen

    private const val TEXT_MODE_SYSTEM_ADDENDUM =
        " TEXT MODE: Thomas typed this message in the chat app with audio output disabled. " +
            "Reply cleanly in written form (concise formatting or bullets are fine when helpful) and do NOT call the speak tool."

    private fun store(context: Context): PalomaSessionStore {
        sessionStore?.let { return it }
        return synchronized(this) {
            sessionStore ?: PalomaSessionStore(
                java.io.File(context.applicationContext.filesDir, PalomaSessionStore.FILE_NAME)
            ).also { sessionStore = it }
        }
    }

    private fun syncSessionState(s: PalomaSessionStore, active: PalomaSession, resetLive: Boolean = false) {
        val summaries = s.sessionSummaries()
        _state.update { cur ->
            cur.copy(
                activeSessionId = active.id,
                activeSessionTitle = active.title,
                activeModel = active.model,
                messages = active.messages,
                sessions = summaries,
                liveTranscript = if (resetLive) "" else cur.liveTranscript,
                streamingReply = if (resetLive) "" else cur.streamingReply,
                latestProseBanner = if (resetLive) "" else cur.latestProseBanner,
            )
        }
    }

    fun ensureLoaded(context: Context) {
        loadPrefs(context)
        val s = store(context)
        val active = s.ensureLoaded()
        if (_state.value.activeSessionId != active.id || _state.value.sessions.isEmpty()) {
            archivedMessageCount = active.messages.size
            syncSessionState(s, active, resetLive = false)
        }
    }

    /**
     * Quick voice mode: resumes the most recent session if updated within 12h,
     * otherwise creates a fresh session automatically.
     */
    fun prepareQuickModeSession(context: Context) {
        loadPrefs(context)
        val s = store(context)
        val prevId = _state.value.activeSessionId
        val active = s.prepareQuickModeSession()
        if (prevId != active.id || _state.value.sessions.isEmpty()) {
            archivedMessageCount = active.messages.size
            syncSessionState(s, active, resetLive = prevId != active.id)
        }
    }

    fun createNewSession(context: Context, model: String = PalomaModels.DEFAULT_MODEL) {
        archiveConversationIfNeeded(context)
        stopActiveRun()
        val s = store(context)
        val created = s.createNewSession(model)
        archivedMessageCount = created.messages.size
        syncSessionState(s, created, resetLive = true)
    }

    fun selectSession(context: Context, sessionId: String) {
        val s = store(context)
        if (_state.value.activeSessionId == sessionId) return
        archiveConversationIfNeeded(context)
        stopActiveRun()
        val selected = s.selectSession(sessionId) ?: return
        archivedMessageCount = selected.messages.size
        syncSessionState(s, selected, resetLive = true)
    }

    fun deleteSession(context: Context, sessionId: String) {
        val s = store(context)
        val deletingActive = _state.value.activeSessionId == sessionId
        if (deletingActive) {
            stopActiveRun()
        }
        val next = s.deleteSession(sessionId)
        if (deletingActive) {
            archivedMessageCount = next.messages.size
        }
        syncSessionState(s, next, resetLive = deletingActive)
    }

    fun setSessionModel(context: Context, model: String) {
        val s = store(context)
        val updated = s.setActiveModel(model)
        syncSessionState(s, updated, resetLive = false)
    }

    private const val SYSTEM_PROMPT =
        "You are Paloma, Thomas Marchand's voice-first personal assistant on his Motorola Razr 60 Ultra. " +
            "VOICE STYLE (CRITICAL): Reply in the exact language Thomas speaks (even after English tool outputs, ALWAYS match Thomas's language — French if he spoke French). Be ultra-concise and conversational — " +
            "default to 1-2 short, punchy spoken sentences (under 30 words total) with ZERO preamble, ZERO markdown headings, and ZERO bullet lists, unless Thomas explicitly asks for a detailed breakdown. " +
            "Use tools when helpful: memory_recall/memory_retain for spark-memory, orb_start_mission/orb_list_missions for heavy tasks, " +
            "web_search for live facts, and phone_* tools to inspect or control the phone. " +
            "For phone control: use phone_open_app (fuzzy-matches any installed app; 'mail' opens Proton Mail), phone_open_url for searches, " +
                "phone_screen(mode='tree'|'vision'|'both') to inspect UI with numbered [1],[2] elements, phone_tap(index/query/x,y,long_press) to tap, " +
                "phone_type(text, submit='true'|'false'), phone_gesture(scroll|swipe|key|wait), phone_take_photo for camera, " +
                "phone_context(notifications|calendar|contacts|clipboard|recent_files), and phone_system(timer|alarm|flashlight|volume|brightness|wifi|bluetooth|dnd|clipboard_set|compose_email|share_file) for instant native actions. " +
                "MESSAGING RULE (CRITICAL): In WhatsApp, Telegram, or Signal, NEVER assume Enter sends the message — always pass submit='false' to phone_type, then call phone_screen and tap the Send/Envoyer button, and verify the message appears in the chat before saying it was sent! " +
            "Always pass a brief 'comment' (3-6 words, e.g. 'Opening DirtyBiology channel') on phone_* tool calls so Thomas sees your live progress. " +
            "LIVE NARRATION: Use speak(text) to talk to Thomas aloud WITHOUT ending your turn — ideal when asked to browse, scroll, and describe a feed (e.g. Twitter/X, news, messages) live: inspect screen -> speak(text) -> scroll -> inspect -> speak(text), then give a brief closing wrap-up at the end. " +
            "Never narrate raw JSON or tool call syntax in your reply."

    fun releaseBackdropBlur() {
        _state.update { it.copy(backdropBlurEnabled = false) }
    }

    fun updateListening(transcript: String, amplitude: Float, preserveReply: Boolean = false) {
        _state.update {
            it.copy(
                phase = PalomaPhase.Listening,
                overlayVisible = true,
                backdropBlurEnabled = if (preserveReply) it.backdropBlurEnabled else true,
                liveTranscript = transcript,
                streamingReply = if (preserveReply) it.streamingReply else "",
                micAmplitude = amplitude.coerceIn(0f, 1f),
            )
        }
    }

    fun finishAutoListenTimeout() {
        _state.update {
            if (it.phase == PalomaPhase.Listening) {
                it.copy(
                    phase = PalomaPhase.Idle,
                    micAmplitude = 0f,
                )
            } else it
        }
    }

    @Volatile
    private var ttsJob: Job? = null
    @Volatile
    private var activeAudioTrack: android.media.AudioTrack? = null
    @Volatile
    private var activeTtsWebSocket: okhttp3.WebSocket? = null
    @Volatile
    private var ttsQueue: kotlinx.coroutines.channels.Channel<String>? = null

    private fun createPcm24kTrack(): android.media.AudioTrack {
        val sampleRate = 24_000
        val minBuf = android.media.AudioTrack.getMinBufferSize(
            sampleRate,
            android.media.AudioFormat.CHANNEL_OUT_MONO,
            android.media.AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(4096)
        return android.media.AudioTrack.Builder()
            .setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                android.media.AudioFormat.Builder()
                    .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 4)
            .setTransferMode(android.media.AudioTrack.MODE_STREAM)
            .build()
    }

    private fun startStreamingTtsQueue(context: Context, runGen: Long = runGeneration.get()): kotlinx.coroutines.channels.Channel<String>? {
        if (_state.value.isMuted) return null
        val secrets = PalomaConfig.load(context)
        if (!secrets.hasElevenLabsKey && !secrets.hasOpenAiKey) return null
        stopSpeaking()
        val ch = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        ttsQueue = ch
        _state.update { it.copy(isSpeaking = true) }

        fun maybeTriggerAutoListen(completedNormally: Boolean) {
            if (!completedNormally || !activeRunSpeaks) return
            if (isRunCancelled(runGen)) return
            val st = _state.value
            if (!st.autoListenEnabled || st.isMuted || st.externalAgent || !st.overlayVisible) return
            scope.launch(Dispatchers.IO) {
                kotlinx.coroutines.delay(280L)
                if (isRunCancelled(runGen)) return@launch
                val cur = _state.value
                if (cur.autoListenEnabled && !cur.isMuted && !cur.externalAgent &&
                    cur.overlayVisible && !cur.isSpeaking && cur.phase == PalomaPhase.Idle
                ) {
                    onRequestAutoListen?.invoke()
                }
            }
        }

        if (secrets.hasElevenLabsKey && secrets.elevenlabsModelId.contains("flash", ignoreCase = true)) {
            ttsJob = scope.launch(Dispatchers.IO) {
                var track: android.media.AudioTrack? = null
                var completedNormally = false
                val doneLatch = java.util.concurrent.CountDownLatch(1)
                val wsUrl = "wss://api.elevenlabs.io/v1/text-to-speech/${secrets.elevenlabsVoiceId}/stream-input" +
                    "?model_id=${secrets.elevenlabsModelId}&output_format=pcm_24000&optimize_streaming_latency=3"
                val wsReq = Request.Builder()
                    .url(wsUrl)
                    .header("xi-api-key", secrets.elevenlabsApiKey)
                    .build()
                val ws = PalomaConfig.httpClient.newWebSocket(
                    wsReq,
                    object : okhttp3.WebSocketListener() {
                        override fun onOpen(webSocket: okhttp3.WebSocket, response: okhttp3.Response) {
                            val bos = JSONObject().apply {
                                put("text", " ")
                                put(
                                    "voice_settings",
                                    JSONObject().apply {
                                        put("stability", 0.45)
                                        put("similarity_boost", 0.78)
                                        put("use_speaker_boost", true)
                                    },
                                )
                                put("xi_api_key", secrets.elevenlabsApiKey)
                            }.toString()
                            webSocket.send(bos)
                        }

                        override fun onMessage(webSocket: okhttp3.WebSocket, text: String) {
                            if (_state.value.isMuted) {
                                webSocket.close(1000, "muted")
                                doneLatch.countDown()
                                return
                            }
                            try {
                                val obj = JSONObject(text)
                                val b64 = if (obj.isNull("audio")) "" else obj.optString("audio", "")
                                if (b64.isNotEmpty()) {
                                    val pcm = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                                    val evenLen = pcm.size and 1.inv()
                                    if (evenLen > 0) {
                                        if (track == null) {
                                            track = createPcm24kTrack().also {
                                                activeAudioTrack = it
                                                it.play()
                                            }
                                        }
                                        track?.write(pcm, 0, evenLen)
                                    }
                                }
                                if (obj.optBoolean("isFinal", false)) {
                                    doneLatch.countDown()
                                }
                            } catch (t: Throwable) {
                                android.util.Log.w("PalomaTTS", "ElevenLabs WS parse error: ${t.message}")
                            }
                        }

                        override fun onClosed(webSocket: okhttp3.WebSocket, code: Int, reason: String) {
                            doneLatch.countDown()
                        }

                        override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: okhttp3.Response?) {
                            android.util.Log.w("PalomaTTS", "ElevenLabs WS failed: ${t.message}")
                            doneLatch.countDown()
                        }
                    },
                )
                activeTtsWebSocket = ws
                try {
                    for (rawSentence in ch) {
                        if (_state.value.isMuted) break
                        val clean = rawSentence.replace(Regex("[*_`#]+"), "").trim()
                        if (clean.isEmpty()) continue
                        val msg = JSONObject().apply {
                            put("text", "$clean ")
                            put("try_trigger_generation", true)
                        }.toString()
                        ws.send(msg)
                    }
                    ws.send(JSONObject().put("text", "").toString())
                    doneLatch.await(25, java.util.concurrent.TimeUnit.SECONDS)
                    completedNormally = !_state.value.isMuted && !isRunCancelled(runGen)
                } catch (_: Throwable) {
                } finally {
                    try {
                        ws.close(1000, "done")
                    } catch (_: Throwable) {
                    }
                    if (activeTtsWebSocket === ws) activeTtsWebSocket = null
                    try {
                        track?.pause()
                        track?.flush()
                        track?.release()
                    } catch (_: Throwable) {
                    }
                    if (activeAudioTrack === track) activeAudioTrack = null
                    _state.update { it.copy(isSpeaking = false) }
                    maybeTriggerAutoListen(completedNormally)
                }
            }
            return ch
        }

        ttsJob = scope.launch(Dispatchers.IO) {
            var track: android.media.AudioTrack? = null
            var completedNormally = false
            var lockedVoiceId: String? = null
            var previousText = ""
            try {
                for (rawSentence in ch) {
                    if (_state.value.isMuted) break
                    val clean = rawSentence.replace(Regex("[*_`#]+"), "").trim()
                    if (clean.isEmpty()) continue

                    val req = if (secrets.hasElevenLabsKey) {
                        val voiceId = lockedVoiceId ?: (
                            if (looksFrench(clean)) secrets.elevenlabsVoiceIdFr else secrets.elevenlabsVoiceId
                        ).also { lockedVoiceId = it }
                        val elBody = JSONObject().apply {
                            put("text", clean.take(1500))
                            put("model_id", secrets.elevenlabsModelId)
                            if (previousText.isNotEmpty()) {
                                put("previous_text", previousText.takeLast(300))
                            }
                            put(
                                "voice_settings",
                                JSONObject().apply {
                                    put("stability", 0.45)
                                    put("similarity_boost", 0.78)
                                    put("use_speaker_boost", true)
                                },
                            )
                        }.toString()
                        previousText = if (previousText.isEmpty()) clean else "$previousText $clean"
                        Request.Builder()
                            .url("https://api.elevenlabs.io/v1/text-to-speech/$voiceId/stream?output_format=pcm_24000")
                            .header("xi-api-key", secrets.elevenlabsApiKey)
                            .post(elBody.toRequestBody(JSON_MEDIA))
                            .build()
                    } else {
                        val bodyJson = JSONObject().apply {
                            put("model", secrets.openaiTtsModel)
                            put("voice", "marin")
                            put("input", clean.take(1500))
                            put("response_format", "pcm")
                            put("instructions", "Speak naturally, warmly, and concisely in the exact language of the text.")
                        }.toString()
                        Request.Builder()
                            .url("https://api.openai.com/v1/audio/speech")
                            .header("Authorization", "Bearer ${secrets.openaiApiKey}")
                            .post(bodyJson.toRequestBody(JSON_MEDIA))
                            .build()
                    }

                    PalomaConfig.httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            android.util.Log.w("PalomaTTS", "Streaming TTS HTTP ${resp.code}")
                            return@use
                        }
                        if (track == null) {
                            track = createPcm24kTrack().also {
                                activeAudioTrack = it
                                it.play()
                            }
                        }
                        val stream = resp.body.byteStream()
                        val buf = ByteArray(4096)
                        var hasCarry = false
                        var carryByte: Byte = 0
                        while (ttsJob?.isActive == true && !_state.value.isMuted) {
                            val offset = if (hasCarry) {
                                buf[0] = carryByte
                                1
                            } else 0
                            val n = stream.read(buf, offset, buf.size - offset)
                            if (n <= 0) break
                            val total = offset + n
                            val evenLen = total and 1.inv()
                            if (evenLen > 0) track?.write(buf, 0, evenLen)
                            hasCarry = (total and 1) != 0
                            if (hasCarry) carryByte = buf[total - 1]
                        }
                    }
                }
                // Let the hardware AudioTrack buffer drain the final syllable cleanly before closing
                if (ttsJob?.isActive == true && !_state.value.isMuted && track != null) {
                    val tailSilence = ByteArray(14_400) // ~300ms of 24kHz 16-bit mono silence
                    track?.write(tailSilence, 0, tailSilence.size)
                    kotlinx.coroutines.delay(340L)
                    completedNormally = !isRunCancelled(runGen)
                }
            } catch (t: Throwable) {
                if (t !is CancellationException) {
                    android.util.Log.w("PalomaTTS", "Streaming TTS failed: ${t.message}")
                }
            } finally {
                try {
                    if (ttsJob?.isActive == true && !_state.value.isMuted) {
                        track?.stop()
                    } else {
                        track?.pause()
                        track?.flush()
                    }
                    track?.release()
                } catch (_: Throwable) {
                }
                if (activeAudioTrack === track) activeAudioTrack = null
                _state.update { it.copy(isSpeaking = false) }
                maybeTriggerAutoListen(completedNormally)
            }
        }
        return ch
    }

    private val FRENCH_WORD_REGEX = Regex(
        """\b(je|tu|il|elle|nous|vous|ils|elles|les|des|une|est|sont|pour|avec|dans|sur|pas|que|qui|mais|bonjour|salut|oui|non|merci|voilà|c'est|j'ai|qu'il|d'un|l'écran)\b""",
        RegexOption.IGNORE_CASE,
    )

    private fun looksFrench(text: String): Boolean {
        if (text.any { it in "éèêëàâùûôîïçœæÉÈÊËÀÂÙÛÔÎÏÇŒÆ" }) return true
        return FRENCH_WORD_REGEX.containsMatchIn(text)
    }

    fun enqueueSpokenUpdate(context: Context, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        _state.update {
            it.copy(
                latestProseBanner = clean,
                activeStepLabel = clean.take(48),
            )
        }
        if (!activeRunSpeaks || _state.value.isMuted) return
        val existing = ttsQueue
        val ch = if (existing != null && !existing.isClosedForSend) {
            existing
        } else {
            startStreamingTtsQueue(context)
        }
        ch?.trySend(clean)
    }

    private fun speakReply(context: Context, text: String) {
        val ch = startStreamingTtsQueue(context) ?: return
        ch.trySend(text)
        ch.close()
    }

    fun stopSpeaking() {
        ttsQueue?.close()
        ttsQueue = null
        try {
            activeTtsWebSocket?.cancel()
        } catch (_: Throwable) {
        }
        activeTtsWebSocket = null
        ttsJob?.cancel()
        ttsJob = null
        val t = activeAudioTrack
        activeAudioTrack = null
        try {
            t?.pause()
            t?.flush()
            t?.stop()
            t?.release()
        } catch (_: Throwable) {
        }
        _state.update { it.copy(isSpeaking = false) }
    }

    fun showError(message: String) {
        stopSpeaking()
        _state.update {
            it.copy(
                overlayVisible = true,
                phase = PalomaPhase.Idle,
                micAmplitude = 0f,
                streamingReply = message,
                latestProseBanner = message,
            )
        }
    }

    fun toggleMute() {
        val nextMuted = !_state.value.isMuted
        if (nextMuted) stopSpeaking()
        _state.update { it.copy(isMuted = nextMuted) }
    }

    fun stopActiveRun() {
        runGeneration.incrementAndGet()
        activeHttpCall.getAndSet(null)?.let { runCatching { it.cancel() } }
        activeJob?.cancel()
        activeJob = null
        ttsQueue?.close()
        stopSpeaking()
        // Kill switch: also revokes every external-agent MCP lease.
        PalomaAgentMcpServer.killSwitch()
        _state.update {
            it.copy(
                phase = PalomaPhase.Idle,
                micAmplitude = 0f,
                externalAgent = false,
                overlayVisible = false,
                activeStepLabel = "",
                backdropBlurEnabled = true,
            )
        }
    }

    fun isRunActive(): Boolean = activeJob?.isActive == true

    /** Shows/clears the "Agent controlling phone" indicator for the external MCP server. */
    fun setExternalAgent(active: Boolean, label: String) {
        _state.update {
            if (active) {
                it.copy(
                    externalAgent = true,
                    overlayVisible = true,
                    phase = PalomaPhase.ControllingPhone,
                    backdropBlurEnabled = false,
                    activeStepLabel = "Agent controlling phone · $label",
                )
            } else if (it.externalAgent) {
                it.copy(
                    externalAgent = false,
                    overlayVisible = false,
                    phase = PalomaPhase.Idle,
                    backdropBlurEnabled = true,
                    activeStepLabel = "",
                )
            } else it
        }
    }

    fun dismissOverlay(context: Context) {
        stopActiveRun()
        _state.update {
            it.copy(
                overlayVisible = false,
                phase = PalomaPhase.Idle,
                liveTranscript = "",
                streamingReply = "",
                latestProseBanner = "",
            )
        }
        archiveConversationIfNeeded(context)
    }

    fun clearConversation(context: Context) {
        createNewSession(context)
    }

    fun submitPrompt(
        context: Context,
        rawPrompt: String,
        showOverlay: Boolean = true,
        speak: Boolean = true,
        attachments: List<PalomaAttachment> = emptyList(),
    ) {
        MonolithSpeechService.stopCapture()
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty() && attachments.isEmpty()) return

        ensureLoaded(context)
        val myGen = runGeneration.incrementAndGet()
        activeHttpCall.getAndSet(null)?.let { runCatching { it.cancel() } }
        activeJob?.cancel()
        activeRunSpeaks = speak
        if (!speak) stopSpeaking()

        val s = store(context)
        val userMsg = PalomaMessage(
            role = "user",
            text = prompt,
            attachments = attachments,
        )
        val updatedSession = s.appendMessage(userMsg)
        val summaries = s.sessionSummaries()
        val displayTranscript = prompt.ifEmpty {
            attachments.joinToString(", ") { it.displayName }
        }
        _state.update {
            it.copy(
                overlayVisible = showOverlay || it.overlayVisible,
                phase = PalomaPhase.Thinking,
                liveTranscript = displayTranscript,
                streamingReply = "",
                micAmplitude = 0f,
                activeSessionId = updatedSession.id,
                activeSessionTitle = updatedSession.title,
                activeModel = updatedSession.model,
                messages = updatedSession.messages,
                sessions = summaries,
            )
        }

        val sessionModel = updatedSession.model
        activeJob = scope.launch {
            try {
                // 1. Fast <50ms local reflex bypass for trivial text-only commands
                if (attachments.isEmpty()) {
                    tryLocalReflex(context, prompt)?.let { reflexReply ->
                        val msg = PalomaMessage(role = "assistant", text = reflexReply)
                        val afterReflex = s.appendMessage(msg)
                        val nextSummaries = s.sessionSummaries()
                        _state.update {
                            it.copy(
                                phase = PalomaPhase.Idle,
                                streamingReply = reflexReply,
                                latestProseBanner = reflexReply,
                                messages = afterReflex.messages,
                                sessions = nextSummaries,
                            )
                        }
                        return@launch
                    }
                }

                // 2. Bounded Pi-style streaming tool-calling loop on OrbRouter (session model)
                runAgentLoop(context, model = sessionModel, speak = speak, runGen = myGen)
            } catch (_: CancellationException) {
                if (runGeneration.get() == myGen) {
                    _state.update { it.copy(phase = PalomaPhase.Idle) }
                }
            } catch (t: Throwable) {
                if (isRunCancelled(myGen)) return@launch
                val err = "Couldn't reach Paloma: ${t.message?.take(90) ?: "network error"}"
                val afterErr = s.appendMessage(PalomaMessage(role = "assistant", text = err))
                val nextSummaries = s.sessionSummaries()
                _state.update {
                    it.copy(
                        phase = PalomaPhase.Idle,
                        streamingReply = err,
                        latestProseBanner = err,
                        messages = afterErr.messages,
                        sessions = nextSummaries,
                    )
                }
            }
        }
    }

    private fun tryLocalReflex(context: Context, raw: String): String? {
        val low = raw.lowercase()
        return when {
            low in listOf("pause", "pause music", "stop music") -> {
                StarshipLiveState.media.value?.controller?.transportControls?.pause()
                "Paused playback."
            }
            low in listOf("play", "resume", "resume music") -> {
                StarshipLiveState.media.value?.controller?.transportControls?.play()
                "Resumed playback."
            }
            low in listOf("next", "next track", "next song", "skip") -> {
                StarshipLiveState.media.value?.controller?.transportControls?.skipToNext()
                "Skipped to next track."
            }
            low == "dark mode" -> {
                PalomaMcpClients.runRoot("cmd uimode night yes")
                "Switched to Dark mode."
            }
            low == "light mode" -> {
                PalomaMcpClients.runRoot("cmd uimode night no")
                "Switched to Light mode."
            }
            low in listOf("go home", "home") -> {
                PalomaMcpClients.runRoot("input keyevent KEYCODE_HOME")
                "Returned home."
            }
            else -> null
        }
    }

    private fun runAgentLoop(context: Context, model: String, speak: Boolean, runGen: Long) {
        val secrets = PalomaConfig.load(context)
        val effectiveModel = PalomaModels.normalize(model)
        val s = store(context)
        if (!secrets.hasRouterKey) {
            val msg = "Paloma secrets not provisioned yet (missing paloma_secrets.json)."
            val afterMsg = s.appendMessage(PalomaMessage(role = "assistant", text = msg))
            val nextSummaries = s.sessionSummaries()
            _state.update {
                it.copy(
                    phase = PalomaPhase.Idle,
                    streamingReply = msg,
                    latestProseBanner = msg,
                    messages = afterMsg.messages,
                    sessions = nextSummaries,
                )
            }
            return
        }

        val verbosityAddendum = when (_state.value.verbosity) {
            PalomaVerbosity.Brief ->
                " VERBOSITY: ULTRA-BRIEF. Answer in at most 1 short spoken sentence (under 18 words) with zero filler."
            PalomaVerbosity.Normal -> ""
            PalomaVerbosity.Detailed ->
                " VERBOSITY: DETAILED. Give a richer, fuller spoken explanation (3 to 6 conversational sentences with helpful context and details), still natural for voice with zero raw markdown syntax."
        }
        val systemPrompt = if (speak) {
            SYSTEM_PROMPT + verbosityAddendum
        } else {
            SYSTEM_PROMPT + TEXT_MODE_SYSTEM_ADDENDUM
        }
        val recentMessages = _state.value.messages.takeLast(12)
        val binaryCutoffIdx = (recentMessages.size - 4).coerceAtLeast(0)
        val apiMessages = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", systemPrompt))
            recentMessages.forEachIndexed { idx, m ->
                val content = PalomaAttachments.buildApiContent(
                    message = m,
                    includeBinaryPayloads = idx >= binaryCutoffIdx,
                )
                put(JSONObject().put("role", m.role).put("content", content))
            }
        }
        val toolsSchema = PalomaMcpClients.buildToolSchemas()
        val executedTools = mutableListOf<PalomaToolTrace>()
        var controllingPhone = false
        var lastNarrationMs = 0L
        val milestoneTools = setOf("phone_open_app", "phone_open_url", "sidesystem_exec", "phone_take_photo", "orb_start_mission")
        var spokeViaTool = false

        fun enqueueSessionSpeech(text: String) {
            if (!speak) return
            val clean = text.trim()
            if (clean.isEmpty() || _state.value.isMuted) return
            val existing = ttsQueue
            val ch = if (existing != null && !existing.isClosedForSend) {
                existing
            } else {
                startStreamingTtsQueue(context, runGen)
            }
            ch?.trySend(clean)
        }

        try {
        for (step in 0 until 25) {
            if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
            val sentenceBuf = StringBuilder()
            val fullTextBuf = StringBuilder()
            var streamedAnySpeech = false

            val responseJson = streamRouterWithFailover(
                secrets = secrets,
                model = effectiveModel,
                messages = apiMessages,
                tools = toolsSchema,
                allowTools = true,
                runGen = runGen,
                onTextDelta = { delta ->
                    if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
                    fullTextBuf.append(delta)
                    sentenceBuf.append(delta)
                    val curText = fullTextBuf.toString()
                    _state.update {
                        it.copy(
                            phase = if (controllingPhone) PalomaPhase.ControllingPhone else PalomaPhase.Streaming,
                            streamingReply = curText,
                            latestProseBanner = curText,
                        )
                    }
                    // Flush clause/sentence-by-sentence to streaming TTS as soon as the first natural pause arrives
                    if (speak) {
                        val sbStr = sentenceBuf.toString()
                        val boundaryIdx = listOf(". ", "? ", "! ", "\n", ", ", "; ")
                            .map { sbStr.indexOf(it) }
                            .filter { it >= 16 }
                            .minOrNull()
                        if (boundaryIdx != null) {
                            val sentence = sbStr.substring(0, boundaryIdx + 1).trim()
                            sentenceBuf.delete(0, boundaryIdx + 2)
                            if (sentence.isNotEmpty() && !isRunCancelled(runGen)) {
                                enqueueSessionSpeech(sentence)
                                streamedAnySpeech = true
                            }
                        }
                    }
                },
            )
            if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
            val choice = responseJson.optJSONArray("choices")?.optJSONObject(0) ?: break
            val msgObj = choice.optJSONObject("message") ?: break
            val content = if (msgObj.isNull("content")) "" else msgObj.optString("content", "").trim()
            val toolCalls = msgObj.optJSONArray("tool_calls")

            if (toolCalls == null || toolCalls.length() == 0) {
                var finalReply = content
                if (finalReply.isBlank() && executedTools.isNotEmpty()) {
                    if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
                    // Model finished tool calls without prose: force a concise answer.
                    val wrapInstruction = if (speak) {
                        "Now give a direct, concise spoken answer (1-2 sentences) to Thomas in the EXACT SAME LANGUAGE as his last message, based on what you just did and saw."
                    } else {
                        "Now give a direct, concise written answer to Thomas in the EXACT SAME LANGUAGE as his last message, based on what you just did and saw."
                    }
                    apiMessages.put(JSONObject().put("role", "user").put("content", wrapInstruction))
                    val summaryJson = try {
                        callRouterWithFailover(secrets, effectiveModel, apiMessages, toolsSchema, allowTools = false, runGen = runGen)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
                    if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
                    val summaryMsg = summaryJson?.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                    val summaryText = if (summaryMsg == null || summaryMsg.isNull("content")) "" else summaryMsg.optString("content", "").trim()
                    if (summaryText.isNotEmpty()) finalReply = summaryText
                }
                if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
                finalReply = finalReply.ifBlank { "Done." }
                val assistantMsg = PalomaMessage(
                    role = "assistant",
                    text = finalReply,
                    tools = executedTools.toList(),
                )
                val afterReply = s.appendMessage(assistantMsg)
                val nextSummaries = s.sessionSummaries()
                _state.update {
                    it.copy(
                        phase = PalomaPhase.Idle,
                        backdropBlurEnabled = true,
                        activeStepLabel = "",
                        streamingReply = finalReply,
                        latestProseBanner = finalReply,
                        messages = afterReply.messages,
                        sessions = nextSummaries,
                    )
                }
                if (speak && !isRunCancelled(runGen)) {
                    if (streamedAnySpeech) {
                        val tail = sentenceBuf.toString().trim()
                        if (tail.isNotEmpty()) enqueueSessionSpeech(tail)
                    } else {
                        enqueueSessionSpeech(finalReply)
                    }
                }
                return
            }

            apiMessages.put(msgObj)
            for (i in 0 until toolCalls.length()) {
                if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
                val tc = toolCalls.optJSONObject(i) ?: continue
                val tcId = tc.optString("id", "call_$i")
                val fn = tc.optJSONObject("function") ?: continue
                val fnName = fn.optString("name")
                val fnArgs = try {
                    JSONObject(fn.optString("arguments", "{}"))
                } catch (_: Throwable) {
                    JSONObject()
                }
                val stepLabel = PalomaMcpClients.describeToolStep(fnName, fnArgs)
                if (fnName == "speak") spokeViaTool = true
                if (fnName.startsWith("phone_") && fnName != "phone_save_note") {
                    controllingPhone = true
                    _state.update {
                        it.copy(
                            phase = PalomaPhase.ControllingPhone,
                            backdropBlurEnabled = false,
                            activeStepLabel = stepLabel,
                        )
                    }
                } else {
                    _state.update { it.copy(activeStepLabel = stepLabel) }
                }
                if (speak && _state.value.narrationEnabled && !spokeViaTool && fnName in milestoneTools && stepLabel.isNotBlank()) {
                    val now = System.currentTimeMillis()
                    if (now - lastNarrationMs >= 4000L) {
                        lastNarrationMs = now
                        enqueueSessionSpeech(stepLabel)
                    }
                }
                if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
                val outcome = PalomaMcpClients.executeTool(context, secrets, fnName, fnArgs)
                if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
                if (outcome.triggeredPhoneControl) {
                    controllingPhone = true
                    _state.update {
                        it.copy(
                            phase = PalomaPhase.ControllingPhone,
                            backdropBlurEnabled = false,
                            activeStepLabel = stepLabel,
                        )
                    }
                }
                executedTools.add(PalomaToolTrace(name = fnName, summary = outcome.output.take(120)))
                apiMessages.put(JSONObject().apply {
                    put("role", "tool")
                    put("tool_call_id", tcId)
                    put("content", outcome.output)
                })
                if (outcome.imageDataUrl != null) {
                    apiMessages.put(JSONObject().apply {
                        put("role", "user")
                        put(
                            "content",
                            JSONArray()
                                .put(JSONObject().put("type", "text").put("text", "Visual screenshot of the current phone screen:"))
                                .put(
                                    JSONObject()
                                        .put("type", "image_url")
                                        .put("image_url", JSONObject().put("url", outcome.imageDataUrl))
                                ),
                        )
                    })
                }
            }
        }

        if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
        val fallbackReply = "J'ai terminé les étapes demandées."
        val afterFallback = s.appendMessage(
            PalomaMessage(
                role = "assistant",
                text = fallbackReply,
                tools = executedTools.toList(),
            )
        )
        val nextSummaries = s.sessionSummaries()
        _state.update {
            it.copy(
                phase = PalomaPhase.Idle,
                backdropBlurEnabled = true,
                activeStepLabel = "",
                streamingReply = fallbackReply,
                latestProseBanner = fallbackReply,
                messages = afterFallback.messages,
                sessions = nextSummaries,
            )
        }
        enqueueSessionSpeech(fallbackReply)
        } finally {
            ttsQueue?.close()
        }
    }

    private fun streamRouterWithFailover(
        secrets: PalomaSecrets,
        model: String,
        messages: JSONArray,
        tools: JSONArray,
        allowTools: Boolean = true,
        runGen: Long,
        onTextDelta: (String) -> Unit,
    ): JSONObject {
        val payload = JSONObject().apply {
            put("model", model)
            put("messages", messages)
            if (allowTools) {
                put("tools", tools)
                put("tool_choice", "auto")
            }
            put("max_tokens", 1024)
            put("reasoning_effort", if (model.contains("deepseek", ignoreCase = true)) "none" else "low")
            put("stream", true)
        }.toString()

        val endpoints = listOf(secrets.orbrouterPrimary, secrets.orbrouterFallback).distinct()
        var lastError: Throwable? = null
        for (base in endpoints) {
            if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
            val req = Request.Builder()
                .url("$base/chat/completions")
                .header("Authorization", "Bearer ${secrets.orbrouterApiKey}")
                .post(payload.toRequestBody(JSON_MEDIA))
                .build()
            val call = PalomaConfig.httpClient.newCall(req)
            activeHttpCall.set(call)
            try {
                if (isRunCancelled(runGen)) {
                    call.cancel()
                    throw CancellationException("Stopped by user")
                }
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val errBody = resp.body.string()
                        lastError = RuntimeException("HTTP ${resp.code}: ${errBody.take(120)}")
                        return@use
                    }
                    val contentAcc = StringBuilder()
                    val toolCallsByIndex = linkedMapOf<Int, Triple<StringBuilder, StringBuilder, StringBuilder>>()
                    resp.body.charStream().buffered().useLines { lines ->
                        for (raw in lines) {
                            if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
                            val line = raw.trim()
                            if (!line.startsWith("data:")) continue
                            val data = line.removePrefix("data:").trim()
                            if (data == "[DONE]" || data.isEmpty()) break
                            val chunk = try { JSONObject(data) } catch (_: Throwable) { continue }
                            val delta = chunk.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: continue
                            if (!delta.isNull("content")) {
                                val piece = delta.optString("content", "")
                                if (piece.isNotEmpty()) {
                                    contentAcc.append(piece)
                                    onTextDelta(piece)
                                }
                            }
                            val tcArr = delta.optJSONArray("tool_calls")
                            if (tcArr != null) {
                                for (i in 0 until tcArr.length()) {
                                    val tc = tcArr.optJSONObject(i) ?: continue
                                    val idx = tc.optInt("index", i)
                                    val entry = toolCallsByIndex.getOrPut(idx) {
                                        Triple(StringBuilder(), StringBuilder(), StringBuilder())
                                    }
                                    val id = tc.optString("id", "")
                                    if (id.isNotEmpty()) entry.first.append(id)
                                    val fn = tc.optJSONObject("function")
                                    if (fn != null) {
                                        val name = fn.optString("name", "")
                                        if (name.isNotEmpty()) entry.second.append(name)
                                        val args = fn.optString("arguments", "")
                                        if (args.isNotEmpty()) entry.third.append(args)
                                    }
                                }
                            }
                        }
                    }
                    val msgOut = JSONObject().apply {
                        put("role", "assistant")
                        put("content", contentAcc.toString())
                        if (toolCallsByIndex.isNotEmpty()) {
                            val arr = JSONArray()
                            for ((idx, triple) in toolCallsByIndex) {
                                arr.put(JSONObject().apply {
                                    put("id", triple.first.toString().ifBlank { "call_$idx" })
                                    put("type", "function")
                                    put("function", JSONObject().apply {
                                        put("name", triple.second.toString())
                                        put("arguments", triple.third.toString())
                                    })
                                })
                            }
                            put("tool_calls", arr)
                        }
                    }
                    return JSONObject().put(
                        "choices",
                        JSONArray().put(JSONObject().put("message", msgOut))
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
                lastError = t
            } finally {
                activeHttpCall.compareAndSet(call, null)
            }
        }
        throw lastError ?: RuntimeException("All OrbRouter endpoints failed")
    }

    private fun callRouterWithFailover(
        secrets: PalomaSecrets,
        model: String,
        messages: JSONArray,
        tools: JSONArray,
        allowTools: Boolean = true,
        runGen: Long,
    ): JSONObject {
        val payload = JSONObject().apply {
            put("model", model)
            put("messages", messages)
            if (allowTools) {
                put("tools", tools)
                put("tool_choice", "auto")
            }
            put("max_tokens", 1024)
            put("reasoning_effort", if (model.contains("deepseek", ignoreCase = true)) "none" else "low")
        }.toString()

        val endpoints = listOf(secrets.orbrouterPrimary, secrets.orbrouterFallback).distinct()
        var lastError: Throwable? = null
        for (base in endpoints) {
            if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
            val req = Request.Builder()
                .url("$base/chat/completions")
                .header("Authorization", "Bearer ${secrets.orbrouterApiKey}")
                .post(payload.toRequestBody(JSON_MEDIA))
                .build()
            val call = PalomaConfig.httpClient.newCall(req)
            activeHttpCall.set(call)
            try {
                if (isRunCancelled(runGen)) {
                    call.cancel()
                    throw CancellationException("Stopped by user")
                }
                call.execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) return JSONObject(body)
                    lastError = RuntimeException("HTTP ${resp.code}: ${body.take(120)}")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
                lastError = t
            } finally {
                activeHttpCall.compareAndSet(call, null)
            }
        }
        throw lastError ?: RuntimeException("All OrbRouter endpoints failed")
    }

    /**
     * Automatically summarizes and archives non-trivial conversations to Hindsight (spark-memory)
     * when the overlay is dismissed or the chat ends. If the phone is offline, the session is
     * persisted to `pending_hindsight.jsonl` and flushed automatically once connectivity returns.
     */
    fun archiveConversationIfNeeded(context: Context) {
        val msgs = _state.value.messages
        val newMsgs = if (msgs.size >= 2 && msgs.size > archivedMessageCount) {
            val slice = msgs.drop(archivedMessageCount)
            if (slice.any { it.text.length >= 24 }) {
                archivedMessageCount = msgs.size
                slice
            } else null
        } else null

        val queueFile = java.io.File(context.filesDir, "pending_hindsight.jsonl")
        if (newMsgs == null && !queueFile.exists()) return

        scope.launch {
            val secrets = PalomaConfig.load(context)
            if (!secrets.hasHindsightKey) return@launch

            val pending = mutableListOf<String>()
            if (queueFile.exists()) {
                try {
                    queueFile.readLines().filter { it.isNotBlank() }.forEach { pending.add(it) }
                } catch (_: Throwable) {
                }
            }
            if (newMsgs != null) {
                val transcript = newMsgs.joinToString("\n") { "${it.role.uppercase()}: ${it.text}" }.take(3000)
                val entry = JSONObject().apply {
                    put("content", "Paloma Razr conversation:\n$transcript")
                    put("context", "paloma-razr-session")
                }.toString()
                pending.add(entry)
            }
            if (pending.isEmpty()) return@launch

            val remaining = mutableListOf<String>()
            var networkFailed = false
            for (line in pending) {
                if (networkFailed) {
                    remaining.add(line)
                    continue
                }
                val ok = try {
                    val obj = JSONObject(line)
                    val res = PalomaMcpClients.hindsightRetain(
                        secrets = secrets,
                        content = obj.optString("content"),
                        contextTag = obj.optString("context", "paloma-razr-session"),
                    )
                    !res.startsWith("Hindsight retain failed") && !res.startsWith("Hindsight error")
                } catch (_: Throwable) {
                    false
                }
                if (!ok) {
                    networkFailed = true
                    remaining.add(line)
                }
            }

            try {
                if (remaining.isEmpty()) {
                    queueFile.delete()
                } else {
                    queueFile.writeText(remaining.joinToString("\n") + "\n")
                }
            } catch (_: Throwable) {
            }
        }
    }
}
