package de.mm20.launcher2.ui.starship.paloma

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject

data class PalomaSecrets(
    val orbrouterPrimary: String = "https://agent-backend.thomas.md/v1",
    val orbrouterFallback: String = "https://orbcore.thomas.md/v1",
    val localLinferUrl: String = "http://127.0.0.1:8090/v1",
    val localModel: String = "qwen4-35b-a3b-heretic-v3",
    val orbrouterApiKey: String = "",
    val model: String = "builtin/assistant",
    val openaiApiKey: String = "",
    val openaiSttModel: String = "gpt-4o-mini-transcribe-2025-12-15",
    val openaiTtsModel: String = "gpt-4o-mini-tts-2025-12-15",
    val elevenlabsApiKey: String = "",
    val elevenlabsVoiceId: String = "jP5jSWhfXz3nfQENMtf4", // British English voice
    val elevenlabsVoiceIdFr: String = "Y54PWsHC8udAjARe8URQ", // Native French voice
    val elevenlabsModelId: String = "eleven_v4_turbo",
    val openaiSearchModel: String = "gpt-5-search-api",
    val sparkWhisperUrl: String = "http://100.77.4.93:8000/v1/audio/transcriptions",
    val hindsightUrl: String = "https://memory.thomas.md",
    val hindsightBank: String = "thomas",
    val hindsightApiKey: String = "",
    val orbApiUrl: String = "https://agent-backend.thomas.md",
    val orbApiKey: String = "",
) {
    val hasRouterKey: Boolean get() = orbrouterApiKey.isNotBlank()
    val hasOpenAiKey: Boolean get() = openaiApiKey.isNotBlank()
    val hasElevenLabsKey: Boolean get() = elevenlabsApiKey.isNotBlank()
    val hasHindsightKey: Boolean get() = hindsightApiKey.isNotBlank()
    val hasOrbApiKey: Boolean get() = orbApiKey.isNotBlank()
}

/**
 * Loads app-private `paloma_secrets.json` (chmod 600 in filesDir) and maintains a
 * shared HTTP/2 OkHttp connection pool pre-warmed on KEYCODE_F13 ACTION_DOWN.
 */
object PalomaConfig {

    const val SECRETS_FILE_NAME = "paloma_secrets.json"

    val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectionPool(ConnectionPool(6, 5, TimeUnit.MINUTES))
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    val fastProbeClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    /** Wake-tolerant HTTP/1.1 client for Android-host `linfer-razrd` (`127.0.0.1:8090`, `--lazy-load`). */
    val localLinferClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    @Volatile
    private var cachedSecrets: PalomaSecrets? = null
    @Volatile
    private var cachedMtime: Long = -1L

    fun load(context: Context): PalomaSecrets {
        val file = File(context.filesDir, SECRETS_FILE_NAME)
        if (!file.exists()) return PalomaSecrets()
        val mtime = file.lastModified()
        val existing = cachedSecrets
        if (existing != null && cachedMtime == mtime) return existing
        return try {
            val j = JSONObject(file.readText())
            val parsed = PalomaSecrets(
                orbrouterPrimary = j.optString("orbrouter_primary", "https://agent-backend.thomas.md/v1").trimEnd('/'),
                orbrouterFallback = j.optString("orbrouter_fallback", "https://orbcore.thomas.md/v1").trimEnd('/'),
                localLinferUrl = j.optString("local_linfer_url", "http://127.0.0.1:8090/v1").trimEnd('/'),
                localModel = j.optString("local_model", "qwen4-35b-a3b-heretic-v3").ifBlank { "qwen4-35b-a3b-heretic-v3" },
                orbrouterApiKey = j.optString("orbrouter_api_key", ""),
                model = j.optString("model", "builtin/assistant"),
                openaiApiKey = j.optString("openai_api_key", ""),
                openaiSttModel = j.optString("openai_stt_model", "gpt-4o-mini-transcribe-2025-12-15"),
                openaiTtsModel = j.optString("openai_tts_model", "gpt-4o-mini-tts-2025-12-15"),
                elevenlabsApiKey = j.optString("elevenlabs_api_key", ""),
                elevenlabsVoiceId = j.optString("elevenlabs_voice_id", "jP5jSWhfXz3nfQENMtf4"),
                elevenlabsVoiceIdFr = j.optString("elevenlabs_voice_id_fr", "Y54PWsHC8udAjARe8URQ"),
                elevenlabsModelId = j.optString("elevenlabs_model_id", "eleven_v4_turbo"),
                openaiSearchModel = j.optString("openai_search_model", "gpt-5-search-api"),
                sparkWhisperUrl = j.optString("spark_whisper_url", "http://100.77.4.93:8000/v1/audio/transcriptions"),
                hindsightUrl = j.optString("hindsight_url", "https://memory.thomas.md").trimEnd('/'),
                hindsightBank = j.optString("hindsight_bank", "thomas"),
                hindsightApiKey = j.optString("hindsight_api_key", ""),
                orbApiUrl = j.optString("orb_api_url", "https://agent-backend.thomas.md").trimEnd('/'),
                orbApiKey = j.optString("orb_api_key", ""),
            )
            cachedSecrets = parsed
            cachedMtime = mtime
            parsed
        } catch (_: Throwable) {
            PalomaSecrets()
        }
    }

    /**
     * Pre-warms DNS + TCP + TLS 1.3 sockets to Cloudflare Anycast OrbRouter & Hindsight
     * on KEYCODE_F13 ACTION_DOWN so the actual LLM request pays ~0ms connection overhead.
     */
    fun prewarmConnections(context: Context) {
        val cfg = load(context)
        listOf(
            "${cfg.orbrouterPrimary}/models",
            "${cfg.hindsightUrl}/health",
        ).forEach { url ->
            try {
                val req = Request.Builder().url(url).head().build()
                httpClient.newCall(req).enqueue(object : Callback {
                    override fun onFailure(call: Call, e: java.io.IOException) {}
                    override fun onResponse(call: Call, response: Response) {
                        response.close()
                    }
                })
            } catch (_: Throwable) {
            }
        }
    }
}
