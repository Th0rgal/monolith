package de.mm20.launcher2.ui.starship.paloma

import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import android.content.ContentUris
import de.mm20.launcher2.notifications.NotificationRepository
import de.mm20.launcher2.ui.starship.StarshipLiveState
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.koin.core.context.GlobalContext

data class PalomaToolOutcome(
    val output: String,
    val triggeredPhoneControl: Boolean = false,
    val imageDataUrl: String? = null,
)

/**
 * Unified 4-MCP tool registry for Paloma:
 * 1. Hindsight (`spark-memory` at https://memory.thomas.md, bank = "thomas")
 * 2. Orb (`https://agent-backend.thomas.md` missions)
 * 3. Phone Control (in-process rooted Android uiautomator + input + intents + notifications)
 * 4. Web Research (`gpt-5-search-api` via PALOMA_OPENAI_API_KEY)
 */
object PalomaMcpClients {

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val APP_ALIASES = mapOf(
        "scribe" to "md.th0rgal.orbvoice",
        "orb" to "sh.sandboxed.dashboard.preview",
        "sidesystem" to "com.th0rgal.sidesystem",
        "camera" to "com.motorola.camera5",
        "spotify" to "com.spotify.music",
        "music" to "com.spotify.music",
        "youtube" to "com.google.android.youtube",
        "x" to "com.twitter.android",
        "twitter" to "com.twitter.android",
        "chrome" to "com.android.chrome",
        "browser" to "com.android.chrome",
        "calendar" to "com.google.android.calendar",
        "settings" to "com.android.settings",
        "telegram" to "org.telegram.messenger",
        "whatsapp" to "com.whatsapp",
        "photos" to "com.google.android.apps.photos",
        "gallery" to "com.google.android.apps.photos",
        "drive" to "com.google.android.apps.docs",
        "maps" to "com.google.android.apps.maps",
        "gmail" to "com.google.android.gm",
    )

    fun buildToolSchemas(): JSONArray {
        return JSONArray().apply {
            put(toolDef("memory_recall", "Recall personal context, preferences, or past conversations from spark-memory (Hindsight).", mapOf("query" to "Search query"), listOf("query")))
            put(toolDef("memory_retain", "Store an important fact, decision, or note into spark-memory (Hindsight).", mapOf("content" to "Concise fact or summary to remember", "context" to "Optional category/context"), listOf("content")))
            put(toolDef("orb_start_mission", "Start a long-running autonomous Orb mission for coding, research, or infrastructure tasks.", mapOf("title" to "Short mission title", "prompt" to "Detailed instructions for Orb"), listOf("title", "prompt")))
            put(toolDef("orb_list_missions", "List active Orb missions and their current status.", emptyMap(), emptyList()))
            put(toolDef("web_search", "Search the live web for up-to-date facts, news, weather, or documentation.", mapOf("query" to "Web search query"), listOf("query")))
            put(toolDef("phone_get_screen", "Inspect the current Android screen interactive UI elements (triggers Dynamic Island mode).", mapOf("comment" to "Optional 3-6 word status shown to user"), emptyList()))
            put(toolDef("phone_see_screen", "Capture a visual screenshot of the current screen so you can see images, icons, web pages, or layouts that are not in the accessibility tree.", mapOf("comment" to "Optional 3-6 word status shown to user"), emptyList()))
            put(toolDef("phone_take_photo", "Take a photo using the phone camera (back or front) and inspect it visually.", mapOf("lens" to "Optional: 'back' (default) or 'front'", "comment" to "Optional 3-6 word status shown to user"), emptyList()))
            put(toolDef("phone_tap_text", "Find and tap the first visible UI element whose text or content description matches 'query' (case-insensitive). Prefer this over raw phone_tap coordinates!", mapOf("query" to "Visible button/label text to tap", "comment" to "Optional 3-6 word status shown to user"), listOf("query")))
            put(toolDef("phone_tap", "Tap exact screen coordinates (x, y) on the phone.", mapOf("x" to "X pixel coordinate", "y" to "Y pixel coordinate", "comment" to "Optional 3-6 word status shown to user"), listOf("x", "y")))
            put(toolDef("phone_long_press", "Long-press screen coordinates (x, y) for 700ms (e.g. to download an image in Chrome or open a context menu).", mapOf("x" to "X pixel coordinate", "y" to "Y pixel coordinate", "comment" to "Optional 3-6 word status shown to user"), listOf("x", "y")))
            put(toolDef("phone_type", "Type text into the currently focused field on the phone. Set submit='false' when typing a chat message before tapping Send.", mapOf("text" to "Text to type", "submit" to "Optional: 'true' (default, presses Enter) or 'false'", "comment" to "Optional 3-6 word status shown to user"), listOf("text")))
            put(toolDef("phone_scroll", "Scroll the active screen cleanly in a direction.", mapOf("direction" to "One of: down, up, left, right", "comment" to "Optional 3-6 word status shown to user"), listOf("direction")))
            put(toolDef("phone_press_key", "Press a hardware/navigation key on the phone.", mapOf("key" to "One of: back, home, enter, recent, volume_up, volume_down, media_play_pause", "comment" to "Optional 3-6 word status shown to user"), listOf("key")))
            put(toolDef("phone_swipe", "Swipe from (x1, y1) to (x2, y2) on the phone.", mapOf("x1" to "Start X", "y1" to "Start Y", "x2" to "End X", "y2" to "End Y", "comment" to "Optional 3-6 word status shown to user"), listOf("x1", "y1", "x2", "y2")))
            put(toolDef("phone_open_app", "Open an Android app by name or package name.", mapOf("app" to "App name (e.g. spotify, camera, chrome, orb, scribe) or package name", "comment" to "Optional 3-6 word status shown to user"), listOf("app")))
            put(toolDef("phone_open_url", "Open a URL directly on the active screen (e.g. https://www.youtube.com/results?search_query=cat+videos or https://www.google.com/search?q=...). Prefer this for YouTube or web searches!", mapOf("url" to "Full https:// URL", "comment" to "Optional 3-6 word status shown to user"), listOf("url")))
            put(toolDef("phone_wait", "Wait briefly (0.5 to 4 seconds) for a web page or app to finish loading before reading the screen.", mapOf("seconds" to "Seconds to wait (e.g. 1.5)", "comment" to "Optional 3-6 word status shown to user"), listOf("seconds")))
            put(toolDef("phone_get_notifications", "Read active unread notifications on the phone.", emptyMap(), emptyList()))
            put(toolDef("phone_read_calendar", "Read upcoming calendar events for the next 48 hours.", emptyMap(), emptyList()))
            put(toolDef("phone_save_note", "Append a quick note to Monolith's Today Quick Note scratchpad.", mapOf("text" to "Note text to save"), listOf("text")))
        }
    }

    fun describeToolStep(name: String, args: JSONObject): String {
        val comment = args.optString("comment", "").trim()
        if (comment.isNotEmpty()) return comment
        return when (name) {
            "phone_get_screen" -> "Reading screen…"
            "phone_see_screen" -> "Looking at screen…"
            "phone_take_photo" -> "Taking photo…"
            "phone_tap_text" -> "Tapping '${args.optString("query").take(24)}'…"
            "phone_tap" -> "Tapping screen…"
            "phone_long_press" -> "Long-pressing screen…"
            "phone_type" -> "Typing '${args.optString("text").take(24)}'…"
            "phone_scroll" -> "Scrolling ${args.optString("direction", "down")}…"
            "phone_press_key" -> "Pressing ${args.optString("key", "back")}…"
            "phone_swipe" -> "Swiping screen…"
            "phone_open_app" -> "Opening ${args.optString("app").take(20)}…"
            "phone_open_url" -> "Opening link…"
            "phone_wait" -> "Waiting for page…"
            "web_search" -> "Searching web…"
            "memory_recall" -> "Checking memory…"
            "memory_retain" -> "Saving to memory…"
            "orb_start_mission" -> "Starting Orb mission…"
            "phone_get_notifications" -> "Reading notifications…"
            "phone_read_calendar" -> "Checking calendar…"
            else -> "Working…"
        }
    }

    fun executeTool(
        context: Context,
        secrets: PalomaSecrets,
        name: String,
        args: JSONObject,
    ): PalomaToolOutcome {
        val outcome = executeToolInternal(context, secrets, name, args)
        android.util.Log.d("PalomaMCP", "exec $name args=${args.toString().take(120)} -> ${outcome.output.take(140)}")
        return outcome
    }

    private fun executeToolInternal(
        context: Context,
        secrets: PalomaSecrets,
        name: String,
        args: JSONObject,
    ): PalomaToolOutcome {
        return when (name) {
            "memory_recall" -> PalomaToolOutcome(hindsightRecall(secrets, args.optString("query")))
            "memory_retain" -> PalomaToolOutcome(hindsightRetain(secrets, args.optString("content"), args.optString("context", "paloma-razr")))
            "orb_start_mission" -> PalomaToolOutcome(orbStartMission(secrets, args.optString("title"), args.optString("prompt")))
            "orb_list_missions" -> PalomaToolOutcome(orbListMissions(secrets))
            "web_search" -> PalomaToolOutcome(webSearch(secrets, args.optString("query")))
            "phone_get_screen" -> PalomaToolOutcome(phoneGetScreenTree(context), triggeredPhoneControl = true)
            "phone_see_screen" -> {
                val dataUrl = captureScreenDataUrl(context)
                if (dataUrl != null) {
                    PalomaToolOutcome(
                        output = "Captured visual screenshot of the active screen (attached as image).",
                        triggeredPhoneControl = true,
                        imageDataUrl = dataUrl,
                    )
                } else {
                    PalomaToolOutcome("Failed to capture screenshot; fall back to phone_get_screen.", triggeredPhoneControl = true)
                }
            }
            "phone_take_photo" -> {
                val lens = args.optString("lens", "back").trim().lowercase(Locale.US)
                val dataUrl = captureCameraPhotoDataUrl(context, front = lens == "front")
                if (dataUrl != null) {
                    PalomaToolOutcome(
                        output = "Captured photo with ${if (lens == "front") "front" else "back"} camera (attached as image).",
                        triggeredPhoneControl = false,
                        imageDataUrl = dataUrl,
                    )
                } else {
                    PalomaToolOutcome("Failed to capture camera photo (ensure CAMERA permission is granted).")
                }
            }
            "phone_long_press" -> {
                val x = args.optInt("x", 0)
                val y = args.optInt("y", 0)
                val d = activeDisplayId(context)
                val a11yOk = de.mm20.launcher2.ui.starship.MonolithCoverRedirectService.instance
                    ?.dispatchSwipeGesture(d, x.toFloat(), y.toFloat(), x.toFloat(), y.toFloat(), 720L) == true
                if (!a11yOk) runRoot("input -d $d swipe $x $y $x $y 720")
                Thread.sleep(450L)
                PalomaToolOutcome("Long-pressed ($x, $y) on display $d.", triggeredPhoneControl = true)
            }
            "phone_tap_text" -> {
                val query = args.optString("query").trim()
                val d = activeDisplayId(context)
                val tree = phoneGetScreenTree(context)
                val regex = Regex("""\b(\d+),(\d+)\b""")
                val matchedLine = tree.lineSequence().firstOrNull { it.contains(query, ignoreCase = true) && regex.containsMatchIn(it) }
                val match = matchedLine?.let { regex.find(it) }
                if (match != null) {
                    val x = match.groupValues[1].toInt()
                    val y = match.groupValues[2].toInt()
                    val a11yOk = de.mm20.launcher2.ui.starship.MonolithCoverRedirectService.instance
                        ?.dispatchTapGesture(d, x.toFloat(), y.toFloat()) == true
                    if (!a11yOk) runRoot("input -d $d tap $x $y")
                    Thread.sleep(450L)
                    val afterTree = phoneGetScreenTree(context)
                    val changed = afterTree != tree
                    val note = if (changed) "Screen updated." else "WARNING: screen unchanged — try a different element, phone_tap(x,y), or phone_scroll."
                    PalomaToolOutcome("Tapped '$query' at ($x, $y) on display $d. $note", triggeredPhoneControl = true)
                } else {
                    PalomaToolOutcome("Could not find element matching '$query' on screen. Try phone_get_screen or phone_scroll.", triggeredPhoneControl = true)
                }
            }
            "phone_scroll" -> {
                val dir = args.optString("direction", "down").lowercase(Locale.US)
                val d = activeDisplayId(context)
                val beforeTree = phoneGetScreenTree(context)
                val a11yOk = de.mm20.launcher2.ui.starship.MonolithCoverRedirectService.instance
                    ?.scrollDisplay(d, dir) == true
                if (!a11yOk) {
                    val isCover = d != 0
                    val w = if (isCover) 1080 else 1224
                    val h = if (isCover) 1272 else 2992
                    val (x1, y1, x2, y2) = when (dir) {
                        "up" -> listOf(w / 2, (h * 0.28f).toInt(), w / 2, (h * 0.78f).toInt())
                        "left" -> listOf((w * 0.80f).toInt(), h / 2, (w * 0.20f).toInt(), h / 2)
                        "right" -> listOf((w * 0.20f).toInt(), h / 2, (w * 0.80f).toInt(), h / 2)
                        else -> listOf(w / 2, (h * 0.78f).toInt(), w / 2, (h * 0.28f).toInt())
                    }
                    runRoot("input -d $d swipe $x1 $y1 $x2 $y2 280")
                }
                Thread.sleep(450L)
                val afterTree = phoneGetScreenTree(context)
                val note = if (afterTree != beforeTree) "Screen updated." else "WARNING: screen unchanged (may be at end of scroll or non-scrollable)."
                PalomaToolOutcome("Scrolled $dir on display $d. $note", triggeredPhoneControl = true)
            }
            "phone_wait" -> {
                val secs = args.optDouble("seconds", 1.5).coerceIn(0.5, 4.0)
                Thread.sleep((secs * 1000.0).toLong())
                PalomaToolOutcome("Waited ${secs}s.", triggeredPhoneControl = true)
            }
            "phone_press_key" -> {
                val key = args.optString("key", "back").lowercase(Locale.US)
                val d = activeDisplayId(context)
                val keyCode = when (key) {
                    "home" -> 3
                    "enter" -> 66
                    "recent" -> 187
                    "volume_up" -> 24
                    "volume_down" -> 25
                    "media_play_pause" -> 85
                    else -> 4 // back
                }
                runRoot("input -d $d keyevent $keyCode")
                PalomaToolOutcome("Pressed $key (keycode $keyCode) on display $d", triggeredPhoneControl = true)
            }
            "phone_tap" -> {
                val x = args.optInt("x", 0)
                val y = args.optInt("y", 0)
                val d = activeDisplayId(context)
                val a11yOk = de.mm20.launcher2.ui.starship.MonolithCoverRedirectService.instance
                    ?.dispatchTapGesture(d, x.toFloat(), y.toFloat()) == true
                if (!a11yOk) runRoot("input -d $d tap $x $y")
                Thread.sleep(300L)
                PalomaToolOutcome("Tapped ($x, $y) on display $d", triggeredPhoneControl = true)
            }
            "phone_type" -> {
                val rawText = args.optString("text").trim()
                val submitRaw = args.optString("submit", "true").trim().lowercase(Locale.US)
                val shouldSubmit = submitRaw != "false" && submitRaw != "0" && submitRaw != "no"
                val d = activeDisplayId(context)
                val setViaA11y = de.mm20.launcher2.ui.starship.MonolithCoverRedirectService.instance
                    ?.setFocusedText(d, rawText) == true
                if (!setViaA11y) {
                    val ascii = java.text.Normalizer.normalize(rawText, java.text.Normalizer.Form.NFD)
                        .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
                        .replace(" ", "%s")
                        .replace("\"", "")
                        .replace("'", "")
                    runRoot("input -d $d text \"$ascii\"")
                }
                if (shouldSubmit) runRoot("input -d $d keyevent 66")
                val suffix = if (shouldSubmit) " and pressed Enter" else ""
                PalomaToolOutcome("Typed '$rawText'$suffix on display $d", triggeredPhoneControl = true)
            }
            "phone_swipe" -> {
                val x1 = args.optInt("x1")
                val y1 = args.optInt("y1")
                val x2 = args.optInt("x2")
                val y2 = args.optInt("y2")
                val d = activeDisplayId(context)
                runRoot("input -d $d swipe $x1 $y1 $x2 $y2 260")
                PalomaToolOutcome("Swiped ($x1,$y1)->($x2,$y2) on display $d", triggeredPhoneControl = true)
            }
            "phone_open_app" -> PalomaToolOutcome(phoneOpenApp(context, args.optString("app")), triggeredPhoneControl = true)
            "phone_open_url" -> PalomaToolOutcome(phoneOpenUrl(context, args.optString("url")), triggeredPhoneControl = true)
            "phone_get_notifications" -> PalomaToolOutcome(phoneGetNotifications())
            "phone_read_calendar" -> PalomaToolOutcome(phoneReadCalendar(context))
            "phone_save_note" -> {
                val text = args.optString("text").trim()
                if (text.isNotEmpty()) {
                    val prefs = context.getSharedPreferences("starship_today", Context.MODE_PRIVATE)
                    val cur = prefs.getString("scratch_note", "").orEmpty().trim()
                    val next = if (cur.isEmpty()) "• $text" else "$cur\n• $text"
                    prefs.edit().putString("scratch_note", next).apply()
                }
                PalomaToolOutcome("Saved to Today Quick Note.")
            }
            else -> PalomaToolOutcome("Unknown tool: $name")
        }
    }

    // --- 1. Hindsight (spark-memory) ---
    fun hindsightRecall(secrets: PalomaSecrets, query: String): String {
        if (query.isBlank()) return "Empty query."
        return try {
            val body = JSONObject().apply {
                put("query", query)
                put("budget", "low")
            }.toString()
            val url = "${secrets.hindsightUrl}/v1/default/banks/${secrets.hindsightBank}/memories/recall"
            val req = Request.Builder()
                .url(url)
                .post(body.toRequestBody(JSON_MEDIA))
                .apply {
                    val token = secrets.hindsightApiKey.ifBlank { secrets.orbrouterApiKey }
                    if (token.isNotBlank()) header("Authorization", "Bearer $token")
                }
                .build()
            PalomaConfig.httpClient.newCall(req).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) "Hindsight recall HTTP ${resp.code}: ${txt.take(180)}"
                else txt.take(2400)
            }
        } catch (t: Throwable) {
            "Hindsight recall unavailable: ${t.message?.take(100)}"
        }
    }

    fun hindsightRetain(secrets: PalomaSecrets, content: String, contextTag: String): String {
        if (content.isBlank()) return "Nothing to retain."
        return try {
            val body = JSONObject().apply {
                put("items", JSONArray().put(JSONObject().apply {
                    put("content", content)
                    put("context", contextTag)
                }))
            }.toString()
            val url = "${secrets.hindsightUrl}/v1/default/banks/${secrets.hindsightBank}/memories"
            val req = Request.Builder()
                .url(url)
                .post(body.toRequestBody(JSON_MEDIA))
                .apply {
                    val token = secrets.hindsightApiKey.ifBlank { secrets.orbrouterApiKey }
                    if (token.isNotBlank()) header("Authorization", "Bearer $token")
                }
                .build()
            PalomaConfig.httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) "Archived to spark-memory."
                else "Hindsight retain HTTP ${resp.code}"
            }
        } catch (t: Throwable) {
            "Hindsight retain error: ${t.message?.take(100)}"
        }
    }

    // --- 2. Orb Missions ---
    private fun orbStartMission(secrets: PalomaSecrets, title: String, prompt: String): String {
        val token = secrets.orbApiKey.ifBlank { secrets.orbrouterApiKey }
        if (token.isBlank()) return "Orb API key not configured."
        return try {
            val body = JSONObject().apply {
                put("title", title.ifBlank { "Paloma Mission" })
                put("prompt", prompt)
            }.toString()
            val req = Request.Builder()
                .url("${secrets.orbApiUrl}/api/control/missions")
                .header("Authorization", "Bearer $token")
                .post(body.toRequestBody(JSON_MEDIA))
                .build()
            PalomaConfig.httpClient.newCall(req).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                if (resp.isSuccessful) "Started Orb mission: ${txt.take(300)}"
                else "Orb start_mission HTTP ${resp.code}: ${txt.take(160)}"
            }
        } catch (t: Throwable) {
            "Orb error: ${t.message?.take(100)}"
        }
    }

    private fun orbListMissions(secrets: PalomaSecrets): String {
        val token = secrets.orbApiKey.ifBlank { secrets.orbrouterApiKey }
        if (token.isBlank()) return "Orb API key not configured."
        return try {
            val req = Request.Builder()
                .url("${secrets.orbApiUrl}/api/control/missions")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            PalomaConfig.httpClient.newCall(req).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return "Orb list HTTP ${resp.code}: ${txt.take(120)}"
                val arr = try {
                    if (txt.trimStart().startsWith("[")) JSONArray(txt)
                    else JSONObject(txt).optJSONArray("missions") ?: JSONObject(txt).optJSONArray("items") ?: JSONArray()
                } catch (_: Throwable) {
                    return txt.take(1500)
                }
                if (arr.length() == 0) return "No missions found on Orb."
                val lines = mutableListOf<String>()
                for (i in 0 until minOf(arr.length(), 10)) {
                    val m = arr.optJSONObject(i) ?: continue
                    val title = m.optString("title", m.optString("id", "untitled")).take(60)
                    val status = m.optString("status", "unknown")
                    lines.add("- [$status] $title")
                }
                lines.joinToString("\n")
            }
        } catch (t: Throwable) {
            "Orb list error: ${t.message?.take(100)}"
        }
    }

    // --- 3. Web Research (OpenAI gpt-5-search-api) ---
    private fun webSearch(secrets: PalomaSecrets, query: String): String {
        if (!secrets.hasOpenAiKey) return "OpenAI search key not configured."
        return try {
            val body = JSONObject().apply {
                put("model", secrets.openaiSearchModel)
                put("messages", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("content", "Answer concisely with key facts and sources: $query")
                }))
            }.toString()
            val req = Request.Builder()
                .url("https://api.openai.com/v1/chat/completions")
                .header("Authorization", "Bearer ${secrets.openaiApiKey}")
                .post(body.toRequestBody(JSON_MEDIA))
                .build()
            PalomaConfig.httpClient.newCall(req).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return "Web search HTTP ${resp.code}: ${txt.take(180)}"
                val content = JSONObject(txt)
                    .optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    .orEmpty()
                content.ifBlank { "No results." }.take(2400)
            }
        } catch (t: Throwable) {
            "Web search error: ${t.message?.take(100)}"
        }
    }

    // --- 4. Rooted Phone Control ---
    private fun activeDisplayId(context: Context): Int {
        return try {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
            val d0 = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)
            val d1 = dm.displays.firstOrNull { it.displayId != android.view.Display.DEFAULT_DISPLAY && it.state == android.view.Display.STATE_ON }
            if (d1 != null && (d0 == null || d0.state != android.view.Display.STATE_ON)) d1.displayId else 0
        } catch (_: Throwable) {
            0
        }
    }

    private fun captureScreenDataUrl(context: Context): String? {
        return try {
            val d = activeDisplayId(context)
            val tmpFile = File(context.cacheDir, "paloma_see_screen.png")
            if (d != 0) {
                val physIds = runRootCapture("dumpsys SurfaceFlinger --display-id | awk '/Display / {print \$2}'")
                    .lines().map { it.trim() }.filter { it.isNotEmpty() }
                val targetPhys = physIds.getOrNull(1)
                if (targetPhys != null) {
                    runRoot("screencap -d $targetPhys -p '${tmpFile.absolutePath}' && chmod 644 '${tmpFile.absolutePath}'")
                } else {
                    runRoot("screencap -p '${tmpFile.absolutePath}' && chmod 644 '${tmpFile.absolutePath}'")
                }
            } else {
                runRoot("screencap -p '${tmpFile.absolutePath}' && chmod 644 '${tmpFile.absolutePath}'")
            }
            if (!tmpFile.exists() || tmpFile.length() < 1000L) return null
            val raw = android.graphics.BitmapFactory.decodeFile(tmpFile.absolutePath) ?: return null
            val targetW = 540
            val scale = targetW.toFloat() / raw.width.coerceAtLeast(1)
            val targetH = (raw.height * scale).toInt().coerceAtLeast(1)
            val scaled = android.graphics.Bitmap.createScaledBitmap(raw, targetW, targetH, true)
            val out = java.io.ByteArrayOutputStream()
            scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 72, out)
            if (scaled !== raw) scaled.recycle()
            raw.recycle()
            tmpFile.delete()
            val b64 = android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
            "data:image/jpeg;base64,$b64"
        } catch (t: Throwable) {
            android.util.Log.w("PalomaMCP", "captureScreenDataUrl failed: ${t.message}")
            null
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun captureCameraPhotoDataUrl(context: Context, front: Boolean = false): String? {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? android.hardware.camera2.CameraManager ?: return null
        val desiredFacing = if (front) {
            android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT
        } else {
            android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK
        }
        val cameraId = try {
            cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) == desiredFacing
            } ?: cm.cameraIdList.firstOrNull()
        } catch (_: Throwable) {
            null
        } ?: return null

        val thread = android.os.HandlerThread("PalomaCamera").apply { start() }
        val handler = android.os.Handler(thread.looper)
        val latch = java.util.concurrent.CountDownLatch(1)
        var jpegBytes: ByteArray? = null
        var cameraDevice: android.hardware.camera2.CameraDevice? = null
        val reader = android.media.ImageReader.newInstance(640, 480, android.graphics.ImageFormat.JPEG, 2)
        reader.setOnImageAvailableListener({ r ->
            try {
                r.acquireLatestImage()?.use { img ->
                    val buf = img.planes[0].buffer
                    val bytes = ByteArray(buf.remaining())
                    buf.get(bytes)
                    jpegBytes = bytes
                }
            } catch (_: Throwable) {
            } finally {
                latch.countDown()
            }
        }, handler)

        return try {
            cm.openCamera(cameraId, object : android.hardware.camera2.CameraDevice.StateCallback() {
                override fun onOpened(camera: android.hardware.camera2.CameraDevice) {
                    cameraDevice = camera
                    try {
                        @Suppress("DEPRECATION")
                        camera.createCaptureSession(
                            listOf(reader.surface),
                            object : android.hardware.camera2.CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: android.hardware.camera2.CameraCaptureSession) {
                                    try {
                                        val req = camera.createCaptureRequest(android.hardware.camera2.CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                            addTarget(reader.surface)
                                            set(android.hardware.camera2.CaptureRequest.CONTROL_AF_MODE, android.hardware.camera2.CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                            set(android.hardware.camera2.CaptureRequest.CONTROL_AE_MODE, android.hardware.camera2.CaptureRequest.CONTROL_AE_MODE_ON)
                                        }
                                        session.capture(req.build(), null, handler)
                                    } catch (_: Throwable) {
                                        latch.countDown()
                                    }
                                }
                                override fun onConfigureFailed(session: android.hardware.camera2.CameraCaptureSession) {
                                    latch.countDown()
                                }
                            },
                            handler,
                        )
                    } catch (_: Throwable) {
                        latch.countDown()
                    }
                }
                override fun onDisconnected(camera: android.hardware.camera2.CameraDevice) {
                    camera.close()
                    latch.countDown()
                }
                override fun onError(camera: android.hardware.camera2.CameraDevice, error: Int) {
                    camera.close()
                    latch.countDown()
                }
            }, handler)
            latch.await(5, java.util.concurrent.TimeUnit.SECONDS)
            val rawBytes = jpegBytes ?: return null
            val bmp = android.graphics.BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return null
            val out = java.io.ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 74, out)
            bmp.recycle()
            val b64 = android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
            "data:image/jpeg;base64,$b64"
        } catch (t: Throwable) {
            android.util.Log.w("PalomaMCP", "captureCameraPhotoDataUrl failed: ${t.message}")
            null
        } finally {
            try { cameraDevice?.close() } catch (_: Throwable) {}
            try { reader.close() } catch (_: Throwable) {}
            try { thread.quitSafely() } catch (_: Throwable) {}
        }
    }

    private fun phoneGetScreenTree(context: Context): String {
        return try {
            val d = activeDisplayId(context)
            // Primary (< 5ms): live AccessibilityService tree on Display #0 or Display #1 (backscreen)
            val a11ySvc = de.mm20.launcher2.ui.starship.MonolithCoverRedirectService.instance
            val a11yTree = a11ySvc?.dumpDisplayTree(d).orEmpty()
            android.util.Log.d("PalomaMCP", "phoneGetScreenTree display=$d a11yConnected=${a11ySvc != null} a11yLen=${a11yTree.length}")
            if (a11yTree.isNotBlank()) return a11yTree

            runRoot("rm -f /data/local/tmp/paloma_ui.xml")
            if (d != 0) {
                runRoot("uiautomator dump --display $d /data/local/tmp/paloma_ui.xml >/dev/null 2>&1 || uiautomator dump /data/local/tmp/paloma_ui.xml >/dev/null 2>&1")
            } else {
                runRoot("uiautomator dump /data/local/tmp/paloma_ui.xml >/dev/null 2>&1")
            }
            val xml = runRootCapture("cat /data/local/tmp/paloma_ui.xml 2>/dev/null")
            if (xml.isBlank()) {
                val top = runRootCapture("dumpsys activity top | grep -E 'ACTIVITY |mResumed=' | head -n 8")
                return if (top.isNotBlank()) "Display $d active (uiautomator unavailable):\n$top" else "Unable to dump screen tree on display $d."
            }
            // Extract compact list of clickable/text nodes with bounds
            val regex = Regex("""text="([^"]*)"[^>]*content-desc="([^"]*)"[^>]*clickable="([^"]*)"[^>]*bounds="(\[\d+,\d+\]\[\d+,\d+\])"""")
            val lines = mutableListOf<String>()
            for (m in regex.findAll(xml)) {
                val t = m.groupValues[1]
                val d = m.groupValues[2]
                val c = m.groupValues[3]
                val b = m.groupValues[4]
                if (t.isNotBlank() || d.isNotBlank() || c == "true") {
                    val label = listOf(t, d).filter { it.isNotBlank() }.joinToString(" / ")
                    if (label.isNotBlank()) lines.add("$label @ $b")
                }
                if (lines.size >= 40) break
            }
            if (lines.isEmpty()) "Screen has no labeled interactive nodes." else lines.joinToString("\n")
        } catch (t: Throwable) {
            "Screen tree error: ${t.message?.take(80)}"
        }
    }

    private fun phoneOpenApp(context: Context, raw: String): String {
        val key = raw.trim().lowercase()
        val pkg = APP_ALIASES[key] ?: APP_ALIASES.entries.firstOrNull { key.contains(it.key) }?.value ?: raw.trim()
        return try {
            val intent = context.packageManager.getLaunchIntentForPackage(pkg)
                ?: return "App not found: $raw"
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val d = activeDisplayId(context)
            if (d != 0) {
                val opts = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(d).toBundle()
                context.startActivity(intent, opts)
            } else {
                context.startActivity(intent)
            }
            Thread.sleep(650)
            "Opened $pkg on display $d"
        } catch (t: Throwable) {
            "Failed to open $raw: ${t.message?.take(60)}"
        }
    }

    private fun phoneOpenUrl(context: Context, rawUrl: String): String {
        val url = rawUrl.trim()
        if (url.isEmpty()) return "Empty URL."
        return try {
            val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val d = activeDisplayId(context)
            if (d != 0) {
                val opts = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(d).toBundle()
                context.startActivity(intent, opts)
            } else {
                context.startActivity(intent)
            }
            "Opened $url on display $d"
        } catch (t: Throwable) {
            "Failed to open URL: ${t.message?.take(60)}"
        }
    }

    private fun phoneGetNotifications(): String {
        return try {
            val repo = GlobalContext.getOrNull()?.get<NotificationRepository>() ?: return "Notifications unavailable."
            val list = repo.notifications
            // Use current snapshot via reflection-free helper if available; fallback to dumpsys
            val out = runRootCapture("dumpsys notification --noredact | grep -E 'pkg=|android.title=|android.text=' | head -n 24")
            out.ifBlank { "No unread notifications." }.take(1800)
        } catch (_: Throwable) {
            "No unread notifications."
        }
    }

    private fun phoneReadCalendar(context: Context): String {
        return try {
            val now = System.currentTimeMillis()
            val end = now + 48L * 3600L * 1000L
            val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(builder, now)
            ContentUris.appendId(builder, end)
            val fmt = SimpleDateFormat("EEE HH:mm", Locale.getDefault())
            val lines = mutableListOf<String>()
            context.contentResolver.query(
                builder.build(),
                arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN),
                "${CalendarContract.Instances.VISIBLE} = 1",
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { c ->
                while (c.moveToNext() && lines.size < 10) {
                    val title = c.getString(0)?.takeIf { it.isNotBlank() } ?: continue
                    val begin = c.getLong(1)
                    lines.add("${fmt.format(Date(begin))} — $title")
                }
            }
            if (lines.isEmpty()) "No events in the next 48 hours." else lines.joinToString("\n")
        } catch (_: Throwable) {
            "Calendar permission unavailable."
        }
    }

    fun runRoot(cmd: String) {
        try {
            Runtime.getRuntime().exec(arrayOf("su", "-c", cmd)).waitFor()
        } catch (_: Throwable) {
        }
    }

    private fun runRootCapture(cmd: String): String {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor()
            out
        } catch (_: Throwable) {
            ""
        }
    }

    private fun toolDef(
        name: String,
        description: String,
        props: Map<String, String>,
        required: List<String>,
    ): JSONObject {
        val properties = JSONObject()
        props.forEach { (k, desc) ->
            properties.put(k, JSONObject().put("type", "string").put("description", desc))
        }
        return JSONObject().apply {
            put("type", "function")
            put("function", JSONObject().apply {
                put("name", name)
                put("description", description)
                put("parameters", JSONObject().apply {
                    put("type", "object")
                    put("properties", properties)
                    put("required", JSONArray(required))
                })
            })
        }
    }
}
