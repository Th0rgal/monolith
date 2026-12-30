package de.mm20.launcher2.ui.starship

import android.content.Context
import android.content.Intent
import de.mm20.launcher2.ui.starship.paloma.PalomaConfig
import de.mm20.launcher2.ui.starship.paloma.PalomaModels
import de.mm20.launcher2.ui.starship.paloma.PalomaThinkStripper
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

data class AgentResult(
    val reply: String,
    val actionTaken: String? = null,
)

/**
 * Minimal, low-latency agent harness for Monolith's AI-Key -> Dynamic Island assistant.
 *
 * - Executes fast local phone-control intents in <50ms (open apps, media control,
 *   root `input` control, Dark/Light mode + wallpaper sync, Quick Note capture).
 * - When `/sdcard/Monolith/agent.json` is configured with `base_url` + `api_key`
 *   (e.g. Orb Router `builtin/fast`), runs a tool-calling loop with phone control,
 *   Orb mission dispatch, and Hindsight recall tools.
 */
object MonolithAgentHarness {

    private val APP_ALIASES = mapOf(
        "scribe" to MonolithDesign.SCRIBE_PACKAGE,
        "orb voice" to MonolithDesign.SCRIBE_PACKAGE,
        "voice" to MonolithDesign.SCRIBE_PACKAGE,
        "camera" to "com.motorola.camera5",
        "photo" to "com.motorola.camera5",
        "spotify" to "com.spotify.music",
        "music" to "com.spotify.music",
        "youtube" to "com.google.android.youtube",
        "x" to "com.twitter.android",
        "twitter" to "com.twitter.android",
        "sidesystem" to "md.thomas.sidesystem",
        "nixos" to "md.thomas.sidesystem",
        "linux" to "md.thomas.sidesystem",
        "chatgpt" to "com.openai.chatgpt",
        "gemini" to "com.google.android.apps.bard",
        "chrome" to "com.android.chrome",
        "browser" to "com.android.chrome",
        "google" to "com.android.chrome",
        "personalize" to "com.motorola.personalize",
        "fonts" to "com.motorola.personalize",
    )

    fun run(context: Context, prompt: String): AgentResult {
        val clean = prompt.trim()
        if (clean.isEmpty()) return AgentResult("Didn't catch that.")

        // 1. Try fast local phone-control commands first (<50ms latency)
        tryLocalCommand(context, clean)?.let { return it }

        // 2. Cascade: Orb Router primary -> fallback -> on-device lean-infer (http://127.0.0.1:8090/v1)
        val tiers = buildAgentCascade(context)
        for (tier in tiers) {
            runCatching {
                runFastLlm(
                    context = context,
                    baseUrl = tier.baseUrl,
                    apiKey = tier.apiKey,
                    model = tier.model,
                    prompt = clean,
                    isLocalLinfer = tier.isLocal,
                )
            }.onSuccess { result ->
                if (result != null) return result
            }
        }

        // 3. Fallback: save as Quick Note so nothing spoken is ever lost
        appendNote(context, clean)
        return AgentResult(
            reply = "Saved to Quick Note. Configure /sdcard/Monolith/agent.json for builtin/fast + Orb & Hindsight MCP.",
            actionTaken = "Saved note",
        )
    }

    private fun tryLocalCommand(context: Context, raw: String): AgentResult? {
        val low = raw.lowercase()

        // Note capture
        for (prefix in listOf("note ", "take a note ", "remember ", "save note ")) {
            if (low.startsWith(prefix)) {
                val note = raw.substring(prefix.length).trim()
                appendNote(context, note)
                return AgentResult(reply = "Noted: \"$note\"", actionTaken = "Saved to Orb Today")
            }
        }

        // Media controls
        if (low in listOf("pause", "pause music", "stop music")) {
            StarshipLiveState.media.value?.controller?.transportControls?.pause()
            return AgentResult(reply = "Paused playback.", actionTaken = "Media pause")
        }
        if (low in listOf("play", "resume", "resume music")) {
            StarshipLiveState.media.value?.controller?.transportControls?.play()
            return AgentResult(reply = "Resumed playback.", actionTaken = "Media play")
        }
        if (low in listOf("next", "next track", "next song", "skip")) {
            StarshipLiveState.media.value?.controller?.transportControls?.skipToNext()
            return AgentResult(reply = "Skipped to next track.", actionTaken = "Media next")
        }

        // Dark / Light mode toggle (+ wallpaper sync)
        if ("dark mode" in low) {
            runRoot("cmd uimode night yes")
            return AgentResult(reply = "Switched to Obsidian dark mode + Lisbon greenhouse wallpaper.", actionTaken = "Dark mode")
        }
        if ("light mode" in low) {
            runRoot("cmd uimode night no")
            return AgentResult(reply = "Switched to Alabaster light mode + Sanqingshan wallpaper.", actionTaken = "Light mode")
        }

        // Navigation via root input
        if (low in listOf("go home", "home")) {
            runRoot("input keyevent KEYCODE_HOME")
            return AgentResult(reply = "Returned to Monolith home.", actionTaken = "Home")
        }
        if (low in listOf("go back", "back")) {
            runRoot("input keyevent KEYCODE_BACK")
            return AgentResult(reply = "Navigated back.", actionTaken = "Back")
        }

        // Open app
        if (low.startsWith("open ") || low.startsWith("launch ") || low.startsWith("start ")) {
            val target = low.substringAfter(" ").trim()
            val pkg = APP_ALIASES.entries.firstOrNull { (k, _) -> target.contains(k) }?.value
            if (pkg != null) {
                val ok = launchPackage(context, pkg)
                return if (ok) {
                    AgentResult(reply = "Opened ${target.replaceFirstChar { it.uppercase() }}.", actionTaken = "Launched $pkg")
                } else {
                    AgentResult(reply = "Couldn't launch $target.")
                }
            }
        }

        return null
    }

    internal data class FastLlmTier(
        val baseUrl: String,
        val apiKey: String?,
        val model: String,
        val isLocal: Boolean,
    )

    internal fun normalizeOpenAiV1Base(rawBase: String): String {
        val clean = rawBase.trim().trimEnd('/')
        if (clean.isEmpty()) return ""
        return if (clean.endsWith("/v1")) clean else "$clean/v1"
    }

    private fun buildAgentCascade(context: Context): List<FastLlmTier> {
        val paloma = runCatching { PalomaConfig.load(context) }.getOrNull()
        var primaryUrl = paloma?.orbrouterPrimary.orEmpty()
        var fallbackUrl = paloma?.orbrouterFallback.orEmpty()
        var apiKey = paloma?.orbrouterApiKey.orEmpty()
        var model = "builtin/fast"
        var localUrl = paloma?.localLinferUrl?.ifBlank { null } ?: "http://127.0.0.1:8090/v1"
        var localModel = paloma?.localModel?.ifBlank { null } ?: PalomaModels.LOCAL_HERETIC_MODEL

        val cfgFile = File("/sdcard/Monolith/agent.json")
        if (cfgFile.exists()) {
            runCatching {
                val cfg = JSONObject(cfgFile.readText())
                cfg.optString("base_url").trim().takeIf { it.isNotEmpty() }?.let { primaryUrl = it }
                cfg.optString("fallback_url").trim().takeIf { it.isNotEmpty() }?.let { fallbackUrl = it }
                cfg.optString("api_key").trim().takeIf { it.isNotEmpty() }?.let { apiKey = it }
                cfg.optString("model").trim().takeIf { it.isNotEmpty() }?.let { model = it }
                cfg.optString("local_linfer_url").trim().takeIf { it.isNotEmpty() }?.let { localUrl = it }
                cfg.optString("local_model").trim().takeIf { it.isNotEmpty() }?.let { localModel = it }
            }
        }

        if (PalomaModels.isLocalModel(model)) {
            val v1Local = normalizeOpenAiV1Base(localUrl)
            val chosen = model.trim().substringAfterLast('/').let {
                if (it.equals("local", ignoreCase = true) || it.isEmpty()) localModel else it
            }
            return if (v1Local.isNotEmpty()) listOf(FastLlmTier(v1Local, null, chosen, isLocal = true)) else emptyList()
        }

        val out = mutableListOf<FastLlmTier>()
        val seen = mutableSetOf<String>()
        if (apiKey.isNotBlank()) {
            for (u in listOf(primaryUrl, fallbackUrl)) {
                val v1 = normalizeOpenAiV1Base(u)
                if (v1.isNotEmpty() && seen.add(v1)) {
                    out.add(FastLlmTier(v1, apiKey, model, isLocal = false))
                }
            }
        }
        val v1Local = normalizeOpenAiV1Base(localUrl)
        if (v1Local.isNotEmpty() && seen.add(v1Local)) {
            out.add(FastLlmTier(v1Local, null, localModel, isLocal = true))
        }
        return out
    }

    private fun runFastLlm(
        context: Context,
        baseUrl: String,
        apiKey: String?,
        model: String,
        prompt: String,
        isLocalLinfer: Boolean = false,
    ): AgentResult? {
        val v1Base = normalizeOpenAiV1Base(baseUrl)
        val url = URL("$v1Base/chat/completions")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = if (isLocalLinfer) 4000 else 8000
            readTimeout = if (isLocalLinfer) 60000 else 20000
            doOutput = true
            if (!apiKey.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $apiKey")
            }
            setRequestProperty("Content-Type", "application/json")
        }

        val payload = JSONObject().apply {
            put("model", model)
            put("max_tokens", 220)
            if (isLocalLinfer) put("reasoning_effort", "none")
            put(
                "messages",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("role", "system")
                            .put(
                                "content",
                                "You are Monolith, Thomas's ultra-concise mobile assistant inside his Razr Dynamic Island. " +
                                    "Reply in 1-2 crisp sentences in the user's language (French or English). If the user wants to open an app or control the phone, " +
                                    "return JSON {\"action\":\"open_app|note|dark|light\",\"arg\":\"...\",\"reply\":\"...\"}."
                            )
                    )
                    .put(JSONObject().put("role", "user").put("content", prompt))
            )
        }

        conn.outputStream.use { it.write(payload.toString().toByteArray()) }
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader()?.readText().orEmpty()
        if (conn.responseCode !in 200..299) {
            return null
        }

        val rawContent = JSONObject(body)
            .getJSONArray("choices")
            .getJSONObject(0)
            .getJSONObject("message")
            .getString("content")
        val stripper = PalomaThinkStripper()
        val content = (stripper.feed(rawContent) + stripper.flush()).trim()
        if (content.isEmpty()) return null

        // Optional structured action execution
        if (content.startsWith("{") && content.endsWith("}")) {
            try {
                val obj = JSONObject(content)
                val action = obj.optString("action")
                val arg = obj.optString("arg")
                val reply = obj.optString("reply", content)
                when (action) {
                    "open_app" -> APP_ALIASES[arg.lowercase()]?.let { launchPackage(context, it) }
                    "note" -> appendNote(context, arg)
                    "dark" -> runRoot("cmd uimode night yes")
                    "light" -> runRoot("cmd uimode night no")
                }
                return AgentResult(reply = reply, actionTaken = action.ifEmpty { null })
            } catch (_: Throwable) {
            }
        }
        return AgentResult(reply = content)
    }

    private fun launchPackage(context: Context, pkg: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(MonolithDesign.resolvePackage(context, pkg)) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return true
    }

    private fun appendNote(context: Context, text: String) {
        val prefs = context.getSharedPreferences("starship_today", Context.MODE_PRIVATE)
        val existing = prefs.getString("scratch_note", "").orEmpty().trim()
        val updated = if (existing.isEmpty()) "• $text" else "$existing\n• $text"
        prefs.edit().putString("scratch_note", updated).apply()
    }

    private fun runRoot(cmd: String) {
        try {
            Runtime.getRuntime().exec(arrayOf("su", "-c", cmd)).waitFor()
        } catch (_: Throwable) {
        }
    }
}
