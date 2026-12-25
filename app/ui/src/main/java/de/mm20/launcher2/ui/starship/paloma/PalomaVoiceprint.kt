package de.mm20.launcher2.ui.starship.paloma

import android.content.Context
import android.net.ConnectivityManager
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONArray

/**
 * Recognises the owner's voice entirely on the device. The profile is learned from push-to-talk
 * utterances (whoever presses the key is the owner); audio is never stored, only embeddings in
 * app-private storage. Without a complete profile every answer is [PalomaVoiceMatch.Unknown].
 */
object PalomaVoiceprint {
    private const val TAG = "PalomaVoiceprint"
    private const val PROFILE_FILE = "paloma_voiceprint.json"
    private const val MODEL_FILE = "paloma_speaker_campplus.onnx"
    private const val MODEL_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx"
    private const val MODEL_SHA256 = "53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b"
    private const val SAMPLE_RATE = 16_000
    private const val MIN_LEARN_BYTES = SAMPLE_RATE * 2 * 2 // 2 s of speech
    private const val MIN_VERIFY_BYTES = SAMPLE_RATE * 2 // 1 s of speech

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloading = AtomicBoolean(false)
    private var extractor: SpeakerEmbeddingExtractor? = null
    private var samples: List<FloatArray>? = null

    private val _learned = MutableStateFlow(0)
    /** Learned samples, capped at [PalomaVoiceMath.SAMPLES_NEEDED]. */
    val learned = _learned.asStateFlow()

    val isReady: Boolean get() = _learned.value >= PalomaVoiceMath.SAMPLES_NEEDED

    /** Loads the profile and fetches the 28 MB model once, on an unmetered network. */
    fun prepare(context: Context) {
        val app = context.applicationContext
        scope.launch {
            synchronized(this@PalomaVoiceprint) { loadProfile(app) }
            downloadModelIfNeeded(app)
        }
    }

    fun learn(context: Context, speechPcm: ByteArray) {
        if (speechPcm.size < MIN_LEARN_BYTES) return
        val app = context.applicationContext
        scope.launch {
            synchronized(this@PalomaVoiceprint) {
                val e = embed(app, speechPcm) ?: return@launch
                store(app, PalomaVoiceMath.learn(loadProfile(app), e))
            }
        }
    }

    /** Blocking (~60 ms); call from a background thread. */
    @Synchronized
    fun verify(context: Context, speechPcm: ByteArray): PalomaVoiceMatch {
        val app = context.applicationContext
        val profile = loadProfile(app)
        if (speechPcm.size < MIN_VERIFY_BYTES || profile.size < PalomaVoiceMath.SAMPLES_NEEDED) return PalomaVoiceMatch.Unknown
        val e = embed(app, speechPcm) ?: return PalomaVoiceMatch.Unknown
        return PalomaVoiceMath.match(profile, e)
    }

    @Synchronized
    fun forget(context: Context) {
        samples = emptyList()
        _learned.value = 0
        File(context.applicationContext.filesDir, PROFILE_FILE).delete()
    }

    private fun embed(app: Context, pcm: ByteArray): FloatArray? = try {
        val model = File(app.filesDir, MODEL_FILE)
        if (!model.exists()) {
            null
        } else {
            val ex = extractor ?: SpeakerEmbeddingExtractor(
                null,
                SpeakerEmbeddingExtractorConfig(model.absolutePath, 2, false, "cpu"),
            ).also { extractor = it }
            val wave = FloatArray(pcm.size / 2) { i ->
                ((pcm[2 * i].toInt() and 0xFF) or (pcm[2 * i + 1].toInt() shl 8)) / 32768f
            }
            val stream = ex.createStream()
            try {
                stream.acceptWaveform(wave, SAMPLE_RATE)
                stream.inputFinished()
                if (ex.isReady(stream)) PalomaVoiceMath.normalize(ex.compute(stream)) else null
            } finally {
                stream.release()
            }
        }
    } catch (t: Throwable) {
        android.util.Log.w(TAG, "Embedding failed: ${t.message}")
        null
    }

    private fun loadProfile(app: Context): List<FloatArray> {
        samples?.let { return it }
        val loaded = try {
            val arr = JSONArray(File(app.filesDir, PROFILE_FILE).readText())
            List(arr.length()) { i ->
                val row = arr.getJSONArray(i)
                FloatArray(row.length()) { row.getDouble(it).toFloat() }
            }
        } catch (_: Throwable) {
            emptyList()
        }
        samples = loaded
        _learned.value = loaded.size.coerceAtMost(PalomaVoiceMath.SAMPLES_NEEDED)
        return loaded
    }

    private fun store(app: Context, next: List<FloatArray>) {
        samples = next
        _learned.value = next.size.coerceAtMost(PalomaVoiceMath.SAMPLES_NEEDED)
        try {
            val arr = JSONArray()
            next.forEach { row -> arr.put(JSONArray().also { a -> row.forEach { a.put(it.toDouble()) } }) }
            val tmp = File(app.filesDir, "$PROFILE_FILE.tmp")
            tmp.writeText(arr.toString())
            tmp.renameTo(File(app.filesDir, PROFILE_FILE))
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "Profile save failed: ${t.message}")
        }
    }

    private fun downloadModelIfNeeded(app: Context) {
        val target = File(app.filesDir, MODEL_FILE)
        if (target.exists() || !downloading.compareAndSet(false, true)) return
        val tmp = File(app.filesDir, "$MODEL_FILE.tmp")
        try {
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            if (cm.isActiveNetworkMetered) return
            val digest = MessageDigest.getInstance("SHA-256")
            PalomaConfig.httpClient.newCall(Request.Builder().url(MODEL_URL).build()).execute().use { resp ->
                if (!resp.isSuccessful) return
                tmp.outputStream().use { out ->
                    val input = resp.body.byteStream()
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                    }
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            if (sha == MODEL_SHA256) {
                tmp.renameTo(target)
                android.util.Log.i(TAG, "Speaker model ready")
            } else {
                android.util.Log.w(TAG, "Speaker model checksum mismatch; discarded")
            }
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "Speaker model download failed: ${t.message}")
        } finally {
            tmp.delete()
            downloading.set(false)
        }
    }
}
