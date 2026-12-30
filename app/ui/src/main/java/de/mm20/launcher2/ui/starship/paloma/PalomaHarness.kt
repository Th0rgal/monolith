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
import kotlinx.coroutines.sync.withLock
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
    val autoListenMode: PalomaAutoListenMode = PalomaAutoListenMode.Questions,
    /** Only the learned voice may answer when the mic opens by itself. */
    val voiceFilterEnabled: Boolean = true,
    /** Talking over Paloma stops her and listens (needs a learned voice). */
    val voiceInterruptEnabled: Boolean = false,
    /** What she last said or found during the current run; stays visible while she controls the phone. */
    val narration: String = "",
    /** Overheard sentence that may or may not have been meant for her. */
    val pendingUtterance: String = "",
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
    private const val KEY_AUTO_LISTEN_MODE = "auto_listen_mode"
    private const val KEY_VOICE_FILTER = "voice_filter"
    private const val KEY_VOICE_INTERRUPT = "voice_interrupt"
    private const val KEY_VERBOSITY = "voice_verbosity"
    private const val KEY_NARRATION = "voice_narration"

    fun loadPrefs(context: Context) {
        if (prefsLoaded) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val autoListen = PalomaAutoListenMode.fromPref(
            prefs.getString(KEY_AUTO_LISTEN_MODE, null),
            if (prefs.contains(KEY_AUTO_LISTEN)) prefs.getBoolean(KEY_AUTO_LISTEN, false) else null,
        )
        val verbosity = PalomaVerbosity.fromPref(prefs.getString(KEY_VERBOSITY, null))
        val narration = prefs.getBoolean(KEY_NARRATION, true)
        prefsLoaded = true
        _state.update {
            it.copy(
                autoListenMode = autoListen,
                voiceFilterEnabled = prefs.getBoolean(KEY_VOICE_FILTER, true),
                voiceInterruptEnabled = prefs.getBoolean(KEY_VOICE_INTERRUPT, false),
                verbosity = verbosity,
                narrationEnabled = narration,
            )
        }
    }

    fun cycleAutoListen(context: Context) {
        loadPrefs(context)
        val next = _state.value.autoListenMode.next()
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_AUTO_LISTEN_MODE, next.prefKey).apply()
        _state.update { it.copy(autoListenMode = next) }
    }

    fun toggleVoiceFilter(context: Context) {
        loadPrefs(context)
        val next = !_state.value.voiceFilterEnabled
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_VOICE_FILTER, next).apply()
        _state.update { it.copy(voiceFilterEnabled = next) }
    }

    fun toggleVoiceInterrupt(context: Context) {
        loadPrefs(context)
        val next = !_state.value.voiceInterruptEnabled
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_VOICE_INTERRUPT, next).apply()
        _state.update { it.copy(voiceInterruptEnabled = next) }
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

    private const val MAX_STEPS = 25
    private const val SILENCE_BEFORE_COMMENT_MS = 8_000L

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
            if (prevId.isNotEmpty()) archiveConversationIfNeeded(context)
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
            "Before typing or sending a message again, check on screen that it was not already sent. " +
            "HONESTY (CRITICAL): Only say an action is done after its tool returned success in this conversation; to do something, call the tool in the same message. " +
            "If something fails twice, change approach; if you cannot finish, say exactly what is done, what is not, and what Thomas should check. " +
            "Look names and targets up first (contacts, then the app); ask Thomas only when nothing or several real candidates match, never guess. " +
            "Never narrate raw JSON or tool call syntax in your reply."

    private const val NARRATION_ADDENDUM =
        " LIVE NARRATION (this overrides brevity while you work): Thomas is listening, not looking at the screen. " +
            "In the SAME message as each tool call that starts a new stage, also write one short spoken sentence as normal content, in Thomas's language: " +
            "what you are about to do, or what you just FOUND (concrete names, facts, numbers) before moving on. " +
            "Say so when something fails and what you try instead. Skip it for trivial repeats (waits, re-reading the same screen). " +
            "When describing a feed, tell him about each item as you scroll. Write 'comment' values in Thomas's language too. " +
            "Plain content is read aloud automatically: use speak(text) only if you cannot add content next to a tool call, and never say the same thing twice."

    private const val QUIET_ADDENDUM =
        " Do not narrate intermediate steps; speak only in your final answer unless Thomas asks for live commentary."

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
                narration = "",
                pendingUtterance = "",
                activeStepLabel = "",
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
                    liveTranscript = "",
                )
            } else it
        }
    }

    /** Bumped whenever speech starts or stops, so a superseded job cannot touch the live state. */
    private val ttsGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    /** elapsedRealtime at which she last finished speaking. */
    @Volatile
    private var lastSpokeAtMs: Long = 0L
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
        val myTts = ttsGeneration.incrementAndGet()
        fun finishedSpeaking() {
            if (ttsGeneration.get() != myTts) return
            lastSpokeAtMs = android.os.SystemClock.elapsedRealtime()
            _state.update { it.copy(isSpeaking = false) }
        }
        val ch = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        ttsQueue = ch
        _state.update { it.copy(isSpeaking = true) }

        fun maybeTriggerAutoListen(completedNormally: Boolean) {
            if (!completedNormally || !activeRunSpeaks) return
            if (isRunCancelled(runGen)) return
            val st = _state.value
            if (!st.autoListenMode.shouldListenAfter(st.streamingReply) || st.isMuted || st.externalAgent || !st.overlayVisible) return
            scope.launch(Dispatchers.IO) {
                kotlinx.coroutines.delay(280L)
                if (isRunCancelled(runGen)) return@launch
                val cur = _state.value
                if (cur.autoListenMode != PalomaAutoListenMode.Off && !cur.isMuted && !cur.externalAgent &&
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
                    finishedSpeaking()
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
                        while (ttsGeneration.get() == myTts && !_state.value.isMuted) {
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
                if (ttsGeneration.get() == myTts && !_state.value.isMuted && track != null) {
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
                    if (ttsGeneration.get() == myTts && !_state.value.isMuted) {
                        track?.stop()
                    } else {
                        track?.pause()
                        track?.flush()
                    }
                    track?.release()
                } catch (_: Throwable) {
                }
                if (activeAudioTrack === track) activeAudioTrack = null
                finishedSpeaking()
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
                narration = clean,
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
        ttsGeneration.incrementAndGet()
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

    /** Stops her work and voice but keeps the conversation on screen, ready for the next press. */
    fun interruptRun() {
        runGeneration.incrementAndGet()
        activeHttpCall.getAndSet(null)?.let { runCatching { it.cancel() } }
        activeJob?.cancel()
        activeJob = null
        stopSpeaking()
        _state.update {
            it.copy(
                phase = PalomaPhase.Idle,
                micAmplitude = 0f,
                activeStepLabel = "",
                streamingReply = it.streamingReply.ifBlank { it.narration },
                overlayVisible = true,
                backdropBlurEnabled = true,
            )
        }
    }

    /**
     * The mic opened by itself and heard [text]: answer it, ignore it, or ask. [onIgnored] lets the
     * caller keep listening. Ignored speech is neither stored nor sent to the assistant.
     */
    fun considerUtterance(context: Context, text: String, speechPcm: ByteArray, onIgnored: () -> Unit) {
        val gen = runGeneration.get()
        val before = _state.value
        val msSince = (android.os.SystemClock.elapsedRealtime() - lastSpokeAtMs).coerceAtLeast(0L)
        _state.update { it.copy(pendingUtterance = text, liveTranscript = text, micAmplitude = 0f) }
        scope.launch {
            val voice = if (before.voiceFilterEnabled) {
                PalomaVoiceprint.verify(context, speechPcm)
            } else {
                PalomaVoiceMatch.Unknown
            }
            val verdict = quickAddressee(voice, asksQuestion(before.streamingReply), msSince)
                ?: askAddressee(context, before.streamingReply, msSince, text)
                ?: if (voice == PalomaVoiceMatch.Owner) PalomaAddressee.Reply else PalomaAddressee.Unsure
            android.util.Log.d("PalomaGate", "voice=$voice verdict=$verdict")
            // A key press, a tap or a new run settled it meanwhile.
            if (runGeneration.get() != gen || _state.value.pendingUtterance != text) return@launch
            when (verdict) {
                PalomaAddressee.Reply -> submitPrompt(context, text, showOverlay = true, speak = true)
                PalomaAddressee.Ignore -> {
                    _state.update { it.copy(pendingUtterance = "", liveTranscript = "") }
                    onIgnored()
                }
                PalomaAddressee.Unsure -> _state.update { it.copy(phase = PalomaPhase.Idle, liveTranscript = "") }
            }
        }
    }

    /** "Yes, that was for you": answers the overheard sentence. Returns false if there is none. */
    fun confirmPendingUtterance(context: Context): Boolean {
        val text = _state.value.pendingUtterance
        if (text.isBlank()) return false
        submitPrompt(context, text, showOverlay = true, speak = true)
        return true
    }

    private fun askAddressee(context: Context, lastLine: String, msSince: Long, text: String): PalomaAddressee? = try {
        val secrets = PalomaConfig.load(context)
        val body = JSONObject()
            .put("model", PalomaModels.DEFAULT_MODEL)
            .put("max_tokens", 10)
            .put("reasoning_effort", "none")
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", ADDRESSEE_PROMPT))
                    .put(
                        JSONObject().put("role", "user").put(
                            "content",
                            "Assistant last said: ${JSONObject.quote(lastLine.takeLast(300))}\n" +
                                "Seconds since: ${msSince / 1000}\nUtterance: ${JSONObject.quote(text.take(500))}",
                        ),
                    ),
            )
        val req = Request.Builder()
            .url("${secrets.orbrouterPrimary}/chat/completions")
            .header("Authorization", "Bearer ${secrets.orbrouterApiKey}")
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()
        PalomaConfig.fastProbeClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) null
            else parseAddressee(
                JSONObject(resp.body.string()).optJSONArray("choices")
                    ?.optJSONObject(0)?.optJSONObject("message")?.optString("content"),
            )
        }
    } catch (t: Throwable) {
        android.util.Log.w("PalomaGate", "Addressee check failed: ${t.message}")
        null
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
                narration = "",
                pendingUtterance = "",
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
                narration = "",
                pendingUtterance = "",
                activeStepLabel = "",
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
        val selectedModel = PalomaModels.normalize(model)
        val s = store(context)
        if (!secrets.hasRouterKey && secrets.localLinferUrl.isBlank()) {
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
            SYSTEM_PROMPT + verbosityAddendum +
                if (_state.value.narrationEnabled) NARRATION_ADDENDUM else QUIET_ADDENDUM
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
        // Photos Thomas attached matter for the whole run, not just the step that first sees them.
        val effectiveModel = PalomaModelRouting.modelFor(selectedModel, apiMessages)
        val toolsSchema = PalomaMcpClients.buildToolSchemas()
        val executedTools = mutableListOf<PalomaToolTrace>()
        var controllingPhone = false
        var toolsRun = 0
        var lastVoicedMs = 0L
        var askedToBackUpClaim = false
        val stuckGuard = PalomaStuckGuard()
        var giveUpReason: String? = null
        val userWritesFrench = looksFrench(recentMessages.lastOrNull { it.role == "user" }?.text.orEmpty())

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
            lastVoicedMs = System.currentTimeMillis()
        }

        fun finish(reply: String) {
            val after = s.appendMessage(PalomaMessage(role = "assistant", text = reply, tools = executedTools.toList()))
            val nextSummaries = s.sessionSummaries()
            _state.update {
                it.copy(
                    phase = PalomaPhase.Idle,
                    backdropBlurEnabled = true,
                    activeStepLabel = "",
                    streamingReply = reply,
                    latestProseBanner = reply,
                    messages = after.messages,
                    sessions = nextSummaries,
                )
            }
        }

        /** One tool-free call that turns what happened so far into the answer; blank on failure. */
        fun wrapUp(instruction: String): String {
            apiMessages.put(JSONObject().put("role", "user").put("content", instruction))
            val json = try {
                callRouterWithFailover(secrets, effectiveModel, apiMessages, toolsSchema, allowTools = false, runGen = runGen)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
            val msg = json?.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            return if (msg == null || msg.isNull("content")) "" else msg.optString("content", "").trim()
        }

        try {
        for (step in 0 until MAX_STEPS) {
            if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
            val chunker = PalomaSpeechChunker()
            val fullTextBuf = StringBuilder()
            // Sentences not voiced yet: intermediate prose when narration is off, or a claim that an
            // action is done while no tool has run (checked once the whole message is known).
            val held = mutableListOf<String>()
            fun voice(sentence: String) {
                val suspicious = toolsRun == 0 && !askedToBackUpClaim && claimsCompletedAction(sentence)
                if (held.isNotEmpty() || suspicious || !_state.value.narrationEnabled) held.add(sentence)
                else enqueueSessionSpeech(sentence)
            }

            val onDelta: (String) -> Unit = { delta ->
                    if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
                    fullTextBuf.append(delta)
                    val curText = fullTextBuf.toString()
                    _state.update {
                        it.copy(
                            phase = if (controllingPhone) PalomaPhase.ControllingPhone else PalomaPhase.Streaming,
                            streamingReply = curText,
                            latestProseBanner = curText,
                            narration = curText.trim().ifEmpty { it.narration },
                        )
                    }
                    // Flush clause/sentence-by-sentence to streaming TTS as soon as the first natural pause arrives
                    if (speak && !isRunCancelled(runGen)) chunker.feed(delta).forEach { voice(it) }
            }
            val stepModel = PalomaModelRouting.modelFor(effectiveModel, apiMessages)
            fun ask(m: String) = streamRouterWithFailover(
                secrets = secrets,
                model = m,
                messages = if (PalomaModels.isTextOnly(m)) PalomaModelRouting.withoutImages(apiMessages) else apiMessages,
                tools = toolsSchema,
                allowTools = true,
                runGen = runGen,
                onTextDelta = onDelta,
            )
            val responseJson = try {
                ask(stepModel)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                // Ergo is a single endpoint without a router chain behind it.
                if (!PalomaModels.isTextOnly(stepModel) || fullTextBuf.isNotEmpty()) throw t
                ask(PalomaModels.DEFAULT_MODEL)
            }
            if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
            val choice = responseJson.optJSONArray("choices")?.optJSONObject(0) ?: break
            val msgObj = choice.optJSONObject("message") ?: break
            val content = if (msgObj.isNull("content")) "" else msgObj.optString("content", "").trim()
            val toolCalls = msgObj.optJSONArray("tool_calls")
            if (speak) chunker.flush()?.let { voice(it) }

            if (toolCalls == null || toolCalls.length() == 0) {
                if (toolsRun == 0 && !askedToBackUpClaim && claimsCompletedAction(content)) {
                    askedToBackUpClaim = true
                    apiMessages.put(msgObj)
                    apiMessages.put(
                        JSONObject().put("role", "user").put(
                            "content",
                            "[Automatic check, not Thomas] No tool ran in this turn. If you were asked to do something now, call the tool. " +
                                "If you were only answering or referring to an earlier completed action, repeat your answer.",
                        )
                    )
                    _state.update { it.copy(phase = PalomaPhase.Thinking, streamingReply = "", narration = "") }
                    continue
                }
                var finalReply = content
                if (finalReply.isBlank() && toolsRun > 0) {
                    finalReply = wrapUp(
                        "Now give a direct, concise ${if (speak) "spoken answer (1-2 sentences)" else "written answer"} to Thomas in the EXACT SAME LANGUAGE " +
                            "as his last message, based on what you just did and saw. Say plainly if something did not work.",
                    )
                    if (speak && finalReply.isNotBlank()) held.add(finalReply)
                }
                if (finalReply.isBlank()) {
                    finalReply = if (userWritesFrench) "Je n'ai pas de réponse à te donner, réessaie." else "I don't have an answer for that, please try again."
                    if (speak) held.add(finalReply)
                }
                // Publish the final text first: auto-listen inspects it when the voice ends.
                finish(finalReply)
                if (!isRunCancelled(runGen)) held.forEach { enqueueSessionSpeech(it) }
                return
            }

            apiMessages.put(msgObj)
            // "It's done" next to the call that is supposed to do it is premature: never voice that.
            if (_state.value.narrationEnabled) held.filterNot { claimsCompletedAction(it) }.forEach { enqueueSessionSpeech(it) }
            if (content.isNotEmpty()) executedTools.add(PalomaToolTrace(name = "said", summary = content.take(240)))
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
                if (fnName == "speak") {
                    val text = fnArgs.optString("text").trim()
                    if (content.isNotEmpty() && (content.contains(text) || text.contains(content))) {
                        // Already voiced as content; answering the call is still required by the protocol.
                        apiMessages.put(JSONObject().put("role", "tool").put("tool_call_id", tcId).put("content", "Already spoken."))
                        continue
                    }
                    lastVoicedMs = System.currentTimeMillis()
                }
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
                // The model stayed silent: voice its own step comment rather than leaving Thomas in the dark.
                val comment = fnArgs.optString("comment").trim()
                if (speak && _state.value.narrationEnabled && content.isEmpty() && comment.isNotEmpty() &&
                    System.currentTimeMillis() - lastVoicedMs >= SILENCE_BEFORE_COMMENT_MS
                ) {
                    _state.update { it.copy(narration = comment) }
                    enqueueSessionSpeech(comment)
                }
                if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
                val outcome = PalomaMcpClients.executeTool(context, secrets, fnName, fnArgs)
                if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
                toolsRun++
                val verdict = stuckGuard.record(fnName, outcome.output)
                if (verdict == PalomaStuckGuard.Verdict.Stop) giveUpReason = "the screen stopped responding to your actions"
                val toolOutput = if (verdict == PalomaStuckGuard.Verdict.Warn) {
                    outcome.output + "\n\nNOTE: several actions in a row changed nothing. Tell Thomas, then try a really different approach once, or stop and explain."
                } else outcome.output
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
                    put("content", toolOutput)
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
            if (giveUpReason != null) break
        }

        // Out of steps or stuck: report what really happened instead of claiming success.
        if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
        val reason = giveUpReason ?: "you reached the step limit"
        val report = wrapUp(
            "Stop now: $reason. In 1-2 sentences, in the EXACT SAME LANGUAGE as Thomas's last message, say what you managed to do, " +
                "what is NOT done or not verified, and what he should check. Never claim success you did not see on screen.",
        ).ifBlank {
            if (userWritesFrench) "Je me suis arrêtée avant la fin et je ne peux pas confirmer le résultat. Vérifie l'écran avant de réessayer."
            else "I stopped before finishing and can't confirm the result. Please check the screen before trying again."
        }
        finish(report)
        enqueueSessionSpeech(report)
        } finally {
            ttsQueue?.close()
        }
    }

    /** Voice needs the first word fast; these models were measured as reliable without reasoning. */
    private fun reasoningEffort(model: String): String =
        if (model.contains("deepseek", ignoreCase = true) || PalomaModels.isTextOnly(model)) "none" else "low"

    internal fun streamRouterWithFailover(
        secrets: PalomaSecrets,
        model: String,
        messages: JSONArray,
        tools: JSONArray,
        allowTools: Boolean = true,
        runGen: Long = runGeneration.get(),
        onTextDelta: (String) -> Unit,
    ): JSONObject {
        val endpoints = buildPalomaEndpointCascade(secrets, model)
        var lastError: Throwable? = null
        for (tier in endpoints) {
            if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
            val tierMessages = if (tier.isLocalLinfer || PalomaModels.isTextOnly(tier.model)) {
                PalomaModelRouting.withoutImages(messages)
            } else {
                messages
            }
            val payload = JSONObject().apply {
                put("model", tier.model)
                put("messages", tierMessages)
                if (allowTools) {
                    put("tools", tools)
                    put("tool_choice", "auto")
                }
                put("max_tokens", 1024)
                put("reasoning_effort", if (tier.isLocalLinfer) "none" else reasoningEffort(tier.model))
                put("stream", true)
            }.toString()

            val reqBuilder = Request.Builder()
                .url("${tier.baseUrl}/chat/completions")
                .post(payload.toRequestBody(JSON_MEDIA))
            if (!tier.apiKey.isNullOrBlank()) {
                reqBuilder.header("Authorization", "Bearer ${tier.apiKey}")
            }
            val client = if (tier.isLocalLinfer) PalomaConfig.localLinferClient else PalomaConfig.httpClient
            val call = client.newCall(reqBuilder.build())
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
                    val thinkStripper = PalomaThinkStripper()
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
                                val rawPiece = delta.optString("content", "")
                                val piece = thinkStripper.feed(rawPiece)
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
                    val trailing = thinkStripper.flush()
                    if (trailing.isNotEmpty()) {
                        contentAcc.append(trailing)
                        onTextDelta(trailing)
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
        throw lastError ?: RuntimeException("All Paloma endpoints (OrbRouter + local lean-infer :8090) failed")
    }

    internal fun callRouterWithFailover(
        secrets: PalomaSecrets,
        model: String,
        messages: JSONArray,
        tools: JSONArray,
        allowTools: Boolean = true,
        runGen: Long = runGeneration.get(),
    ): JSONObject {
        val routedModel = PalomaModelRouting.modelFor(model, messages)
        val endpoints = buildPalomaEndpointCascade(secrets, routedModel)
        var lastError: Throwable? = null
        for (tier in endpoints) {
            if (isRunCancelled(runGen)) throw CancellationException("Stopped by user")
            val tierMessages = if (tier.isLocalLinfer || (PalomaModels.isTextOnly(tier.model) && !PalomaModelRouting.hasUnseenImage(messages))) {
                PalomaModelRouting.withoutImages(messages)
            } else {
                messages
            }
            val payload = JSONObject().apply {
                put("model", tier.model)
                put("messages", tierMessages)
                if (allowTools) {
                    put("tools", tools)
                    put("tool_choice", "auto")
                }
                put("max_tokens", 1024)
                put("reasoning_effort", if (tier.isLocalLinfer) "none" else reasoningEffort(tier.model))
            }.toString()

            val reqBuilder = Request.Builder()
                .url("${tier.baseUrl}/chat/completions")
                .post(payload.toRequestBody(JSON_MEDIA))
            if (!tier.apiKey.isNullOrBlank()) {
                reqBuilder.header("Authorization", "Bearer ${tier.apiKey}")
            }
            val client = if (tier.isLocalLinfer) PalomaConfig.localLinferClient else PalomaConfig.httpClient
            val call = client.newCall(reqBuilder.build())
            activeHttpCall.set(call)
            try {
                if (isRunCancelled(runGen)) {
                    call.cancel()
                    throw CancellationException("Stopped by user")
                }
                call.execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        val parsed = JSONObject(body)
                        val msg = parsed.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                        if (msg != null && !msg.isNull("content")) {
                            val stripper = PalomaThinkStripper()
                            val clean = stripper.feed(msg.optString("content", "")) + stripper.flush()
                            msg.put("content", clean.trim())
                        }
                        return parsed
                    }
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
        throw lastError ?: RuntimeException("All Paloma endpoints (OrbRouter + local lean-infer :8090) failed")
    }

    /**
     * Automatically summarizes and archives non-trivial conversations to Hindsight (spark-memory)
     * when the overlay is dismissed or the chat ends. If the phone is offline, the session is
     * persisted to `pending_hindsight.jsonl` and flushed automatically once connectivity returns.
     */
    private val archiveLock = kotlinx.coroutines.sync.Mutex()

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

        scope.launch { archiveLock.withLock {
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
                    res == PalomaMcpClients.RETAIN_OK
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
        } }
    }
}
