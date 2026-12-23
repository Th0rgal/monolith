package de.mm20.launcher2.ui.starship.paloma

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Binder
import android.os.IBinder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Shared Monolith Speech Service API (usable by both Paloma and Scribe):
 * - Zero idle RAM (0 MB model resident at rest; never competes with SideSystem / Orb local LLMs).
 * - Instant (<30ms) 16kHz PCM16 AudioRecord capture with live RMS amplitude & silence VAD.
 * - Transcribes in-memory WAV via Spark Whisper (primary, ~150-300ms) -> OpenAI
 *   `gpt-4o-mini-transcribe-2025-12-15` (cloud fallback).
 */
class MonolithSpeechService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): MonolithSpeechService = this@MonolithSpeechService
    }

    private val binder = LocalBinder()
    override fun onBind(intent: Intent?): IBinder = binder

    companion object {
        private const val SAMPLE_RATE = 16_000
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile
        private var captureJob: Job? = null

        @Volatile
        private var finishRequested = false
        @Volatile
        private var interruptJob: Job? = null

        fun stopCapture() {
            captureJob?.cancel()
            captureJob = null
        }

        /** Ends the current capture now and transcribes what was heard so far. */
        fun finishCapture() {
            finishRequested = true
        }

        private fun readChunk(recorder: AudioRecord, buf: ShortArray): Pair<ByteArray, Float>? {
            val read = recorder.read(buf, 0, buf.size)
            if (read <= 0) return null
            var sumSq = 0.0
            val bytes = ByteArray(read * 2)
            for (i in 0 until read) {
                val s = buf[i].toInt()
                sumSq += (s * s).toDouble()
                bytes[i * 2] = (s and 0xFF).toByte()
                bytes[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
            }
            return bytes to sqrt(sumSq / read).toFloat()
        }

        fun stopInterruptMonitor() {
            interruptJob?.cancel()
            interruptJob = null
        }

        /**
         * While Paloma speaks, listens (echo-cancelled) for the owner's voice only. [onOwnerSpeaks]
         * receives the last seconds of audio so the beginning of the sentence is not lost.
         */
        @SuppressLint("MissingPermission")
        fun startInterruptMonitor(context: Context, onOwnerSpeaks: (ByteArray) -> Unit) {
            if (interruptJob?.isActive == true || !PalomaVoiceprint.isReady) return
            interruptJob = scope.launch {
                var recorder: AudioRecord? = null
                var echo: android.media.audiofx.AcousticEchoCanceler? = null
                try {
                    val minBuf = AudioRecord.getMinBufferSize(
                        SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    ).coerceAtLeast(3200)
                    val rec = AudioRecord(
                        MediaRecorder.AudioSource.VOICE_COMMUNICATION, SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 4,
                    ).also { recorder = it }
                    if (rec.state != AudioRecord.STATE_INITIALIZED) return@launch
                    if (android.media.audiofx.AcousticEchoCanceler.isAvailable()) {
                        echo = android.media.audiofx.AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
                    }
                    rec.startRecording()
                    val buf = ShortArray(1600)
                    val recent = ArrayDeque<Pair<ByteArray, Boolean>>()
                    var sinceCheck = 0
                    while (isActive) {
                        val (bytes, rms) = readChunk(rec, buf) ?: break
                        recent.addLast(bytes to (rms > 220f))
                        if (recent.size > 25) recent.removeFirst()
                        sinceCheck++
                        val voiced = recent.filter { it.second }
                        if (sinceCheck < 4 || voiced.size < 12) continue
                        sinceCheck = 0
                        val speech = voiced.fold(ByteArrayOutputStream()) { o, c -> o.apply { write(c.first) } }.toByteArray()
                        if (PalomaVoiceprint.verify(context, speech) != PalomaVoiceMatch.Owner) continue
                        val preRoll = recent.fold(ByteArrayOutputStream()) { o, c -> o.apply { write(c.first) } }.toByteArray()
                        if (isActive) onOwnerSpeaks(preRoll)
                        break
                    }
                } catch (t: Throwable) {
                    android.util.Log.w("MonolithSpeech", "Interrupt monitor failed: ${t.message}")
                } finally {
                    runCatching { echo?.release() }
                    runCatching { recorder?.stop() }
                    runCatching { recorder?.release() }
                }
            }
        }

        /**
         * Captures speech with energy-based silence VAD (auto-stops ~750ms after speech ends,
         * max 12s) and transcribes via Spark Whisper -> OpenAI gpt-4o-mini-transcribe.
         *
         * [onUtterance], when given, replaces [onFinalTranscript] and also receives the voiced PCM.
         * [preRoll] is audio already recorded just before this capture.
         */
        @SuppressLint("MissingPermission")
        fun captureAndTranscribe(
            context: Context,
            onAmplitude: (Float) -> Unit,
            onPartialTranscript: (String) -> Unit = {},
            onFinalTranscript: (String) -> Unit = {},
            onError: (String) -> Unit,
            preRoll: ByteArray? = null,
            onUtterance: ((String, ByteArray) -> Unit)? = null,
        ) {
            stopInterruptMonitor()
            captureJob?.cancel()
            finishRequested = false
            captureJob = scope.launch {
                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(3200)

                val recorder = try {
                    AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf * 2,
                    )
                } catch (t: Throwable) {
                    onError("Mic unavailable: ${t.message}")
                    return@launch
                }

                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    recorder.release()
                    onError("Mic not initialized")
                    return@launch
                }

                val secrets = PalomaConfig.load(context)
                val pcm = ByteArrayOutputStream(SAMPLE_RATE * 2 * 4)
                val voiced = ByteArrayOutputStream(SAMPLE_RATE * 2 * 4)
                fun deliver(text: String) {
                    if (onUtterance != null) onUtterance(text, voiced.toByteArray()) else onFinalTranscript(text)
                }
                val buf = ShortArray(1600) // 100ms chunks
                var heardSpeech = preRoll != null
                var silentMs = 0L
                var chunkCount = 0
                var noiseFloor = 45f
                var peakRms = 0f
                var lastPartialMs = 0L
                var partialInFlight = false
                val startMs = System.currentTimeMillis()

                // Real-time WebSocket STT (ElevenLabs Scribe v2 Realtime, ~150ms latency, server VAD)
                val latestPartial = java.util.concurrent.atomic.AtomicReference("")
                val committedText = java.util.concurrent.atomic.AtomicReference<String?>(null)
                val wsFailed = java.util.concurrent.atomic.AtomicBoolean(false)
                var scribeWs: okhttp3.WebSocket? = null
                if (secrets.hasElevenLabsKey) {
                    try {
                        val wsReq = Request.Builder()
                            .url("wss://api.elevenlabs.io/v1/speech-to-text/realtime?model_id=scribe_v2_realtime&audio_format=pcm_16000&commit_strategy=vad&vad_silence_threshold_secs=1.3")
                            .header("xi-api-key", secrets.elevenlabsApiKey)
                            .build()
                        scribeWs = PalomaConfig.httpClient.newWebSocket(
                            wsReq,
                            object : okhttp3.WebSocketListener() {
                                override fun onMessage(webSocket: okhttp3.WebSocket, text: String) {
                                    try {
                                        val obj = JSONObject(text)
                                        val mType = obj.optString("message_type", "")
                                        val transcript = obj.optString("text", "").trim()
                                        when (mType) {
                                            "partial_transcript" -> {
                                                if (transcript.isNotEmpty()) {
                                                    latestPartial.set(transcript)
                                                    onPartialTranscript(transcript)
                                                }
                                            }
                                            "committed_transcript", "committed_transcript_with_timestamps" -> {
                                                if (transcript.isNotEmpty()) {
                                                    committedText.compareAndSet(null, transcript)
                                                }
                                            }
                                        }
                                    } catch (_: Throwable) {
                                    }
                                }

                                override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: okhttp3.Response?) {
                                    android.util.Log.w("MonolithSpeech", "Scribe Realtime WS failed: ${t.message}")
                                    wsFailed.set(true)
                                }
                            },
                        )
                    } catch (t: Throwable) {
                        android.util.Log.w("MonolithSpeech", "Scribe Realtime WS init error: ${t.message}")
                        wsFailed.set(true)
                    }
                }

                fun stream(bytes: ByteArray, commit: Boolean = false) {
                    val ws = scribeWs ?: return
                    if (wsFailed.get()) return
                    ws.send(
                        JSONObject().apply {
                            put("message_type", "input_audio_chunk")
                            put("audio_base_64", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
                            put("sample_rate", SAMPLE_RATE)
                            if (commit) put("commit", true)
                        }.toString(),
                    )
                }

                try {
                    preRoll?.let {
                        pcm.write(it)
                        voiced.write(it)
                        stream(it)
                    }
                    recorder.startRecording()
                    while (isActive) {
                        if (committedText.get() != null || finishRequested) break
                        val (bytes, rms) = readChunk(recorder, buf) ?: break
                        if (!isActive) break
                        val read = bytes.size / 2
                        pcm.write(bytes)
                        stream(bytes)

                        if (rms > peakRms) peakRms = rms
                        chunkCount++
                        if (chunkCount <= 3) {
                            noiseFloor = if (chunkCount == 1) rms else minOf(noiseFloor, rms) * 0.6f + rms * 0.4f
                        } else if (!heardSpeech && rms < noiseFloor * 1.3f) {
                            noiseFloor = noiseFloor * 0.85f + rms * 0.15f
                        }
                        // Never cap below noiseFloor * 1.6f, otherwise background noise keeps
                        // rms > speechThreshold forever and silence detection never triggers.
                        val speechThreshold = maxOf(100f, noiseFloor * 1.65f)
                        val normAmp = ((rms - noiseFloor) / 1400f).coerceIn(0f, 1f)
                        onAmplitude(normAmp)

                        val now = System.currentTimeMillis()
                        val chunkMs = (read * 1000L) / SAMPLE_RATE
                        // Once speech has been heard, require RMS to stay above 12% of peak (capped at 450)
                        // so light ambient noise/handling never prevents silence detection from firing.
                        val activeThreshold = if (heardSpeech) {
                            maxOf(speechThreshold, (peakRms * 0.12f).coerceAtMost(450f))
                        } else {
                            speechThreshold
                        }
                        if (rms > activeThreshold) {
                            heardSpeech = true
                            voiced.write(bytes)
                            silentMs = 0L
                            if ((scribeWs == null || wsFailed.get()) && !partialInFlight && now - lastPartialMs >= 750L && pcm.size() >= 12_800) {
                                partialInFlight = true
                                lastPartialMs = now
                                val snapshot = pcm.toByteArray()
                                launch(Dispatchers.IO) {
                                    try {
                                        val partialText = transcribeWav(context, wrapPcmAsWav(snapshot, SAMPLE_RATE, 1, 16))
                                        if (partialText.isNotBlank()) {
                                            onPartialTranscript(partialText)
                                        }
                                    } finally {
                                        partialInFlight = false
                                    }
                                }
                            }
                        } else if (heardSpeech) {
                            silentMs += chunkMs
                            if (silentMs >= 950L) break
                        }

                        val elapsed = now - startMs
                        if (elapsed >= 20_000L || (!heardSpeech && elapsed >= 7_000L)) break
                    }
                    if (finishRequested && isActive && committedText.get() == null && scribeWs != null) {
                        // Sent by hand: ask for the last words instead of waiting for the server's silence timer.
                        stream(ByteArray(640), commit = true)
                        val waitUntil = System.currentTimeMillis() + 800L
                        while (isActive && committedText.get() == null && !wsFailed.get() && System.currentTimeMillis() < waitUntil) {
                            kotlinx.coroutines.delay(25L)
                        }
                    }
                } finally {
                    try {
                        scribeWs?.close(1000, "done")
                    } catch (_: Throwable) {
                    }
                    try {
                        recorder.stop()
                    } catch (_: Throwable) {
                    }
                    recorder.release()
                    if (isActive) onAmplitude(0f)
                }

                if (!isActive) return@launch

                val realtimeResult = committedText.get()?.takeIf { it.isNotBlank() }
                    ?: latestPartial.get().takeIf { it.isNotBlank() && !wsFailed.get() }
                if (realtimeResult != null) {
                    android.util.Log.d("MonolithSpeech", "Scribe Realtime result: ${realtimeResult.length} chars")
                    deliver(realtimeResult)
                    return@launch
                }

                val rawBytes = pcm.toByteArray()
                android.util.Log.d(
                    "MonolithSpeech",
                    "Capture done: heardSpeech=$heardSpeech bytes=${rawBytes.size} noiseFloor=${noiseFloor.toInt()} peakRms=${peakRms.toInt()}"
                )
                if (!heardSpeech || rawBytes.size < 3200) {
                    // Blank = closed on purpose before saying anything.
                    onError(if (finishRequested) "" else "Didn't hear any speech.")
                    return@launch
                }

                val wav = wrapPcmAsWav(rawBytes, SAMPLE_RATE, 1, 16)
                val text = transcribeWav(context, wav)
                android.util.Log.d("MonolithSpeech", "Transcript result: ${text.length} chars")
                if (text.isNotBlank()) {
                    deliver(text)
                } else {
                    onError("Couldn't transcribe audio.")
                }
            }
        }

        @Volatile
        private var sparkSkipUntilMs: Long = 0L

        fun transcribeWav(context: Context, wavBytes: ByteArray): String {
            val secrets = PalomaConfig.load(context)

            // 1. Primary: Spark Whisper (free, ~150-300ms over lean-mesh/Tailscale)
            // Circuit breaker: skip for 60s if unreachable so we don't stall live partials.
            if (secrets.sparkWhisperUrl.isNotBlank() && System.currentTimeMillis() >= sparkSkipUntilMs) {
                try {
                    val body = MultipartBody.Builder()
                        .setType(MultipartBody.FORM)
                        .addFormDataPart(
                            "file",
                            "paloma.wav",
                            wavBytes.toRequestBody("audio/wav".toMediaType()),
                        )
                        .addFormDataPart("model", "whisper-1")
                        .build()
                    val req = Request.Builder().url(secrets.sparkWhisperUrl).post(body).build()
                    PalomaConfig.fastProbeClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val txt = JSONObject(resp.body?.string().orEmpty()).optString("text", "").trim()
                            if (txt.isNotEmpty()) return txt
                        } else {
                            sparkSkipUntilMs = System.currentTimeMillis() + 60_000L
                            android.util.Log.w("MonolithSpeech", "Spark Whisper HTTP ${resp.code}")
                        }
                    }
                } catch (t: Throwable) {
                    sparkSkipUntilMs = System.currentTimeMillis() + 60_000L
                    android.util.Log.w("MonolithSpeech", "Spark Whisper unreachable (skipping 60s): ${t.message}")
                }
            }

            // 2. Cloud fallback: OpenAI gpt-4o-mini-transcribe-2025-12-15
            if (secrets.hasOpenAiKey) {
                try {
                    val body = MultipartBody.Builder()
                        .setType(MultipartBody.FORM)
                        .addFormDataPart(
                            "file",
                            "paloma.wav",
                            wavBytes.toRequestBody("audio/wav".toMediaType()),
                        )
                        .addFormDataPart("model", secrets.openaiSttModel)
                        .build()
                    val req = Request.Builder()
                        .url("https://api.openai.com/v1/audio/transcriptions")
                        .header("Authorization", "Bearer ${secrets.openaiApiKey}")
                        .post(body)
                        .build()
                    PalomaConfig.httpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val txt = JSONObject(resp.body?.string().orEmpty()).optString("text", "").trim()
                            if (txt.isNotEmpty()) return txt
                        } else {
                            android.util.Log.w("MonolithSpeech", "OpenAI STT HTTP ${resp.code}: ${resp.body?.string()?.take(160)}")
                        }
                    }
                } catch (t: Throwable) {
                    android.util.Log.e("MonolithSpeech", "OpenAI STT failed", t)
                }
            } else {
                android.util.Log.w("MonolithSpeech", "No OpenAI API key in paloma_secrets.json")
            }

            return ""
        }

        private fun wrapPcmAsWav(pcm: ByteArray, sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
            val byteRate = sampleRate * channels * bitsPerSample / 8
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray())
                putInt(36 + pcm.size)
                put("WAVE".toByteArray())
                put("fmt ".toByteArray())
                putInt(16)
                putShort(1)
                putShort(channels.toShort())
                putInt(sampleRate)
                putInt(byteRate)
                putShort((channels * bitsPerSample / 8).toShort())
                putShort(bitsPerSample.toShort())
                put("data".toByteArray())
                putInt(pcm.size)
            }.array()
            return header + pcm
        }
    }
}
