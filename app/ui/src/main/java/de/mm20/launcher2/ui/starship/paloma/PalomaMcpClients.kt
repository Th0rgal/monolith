package de.mm20.launcher2.ui.starship.paloma

import android.content.Context
import android.content.Intent
import java.io.File
import java.util.Locale
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

data class PalomaToolOutcome(
    val output: String,
    val triggeredPhoneControl: Boolean = false,
    val imageDataUrl: String? = null,
)

/**
 * Streamlined 14-tool MCP registry for Paloma:
 * 1. Memory (Hindsight spark-memory)
 * 2. Orb Missions
 * 3. Web Research (OpenAI gpt-5-search-api)
 * 4. Phone UI & Vision (numbered screen tree, multimodal screencap, Camera2, unified tap/type/gesture)
 * 5. Phone System & Context (dynamic PackageManager app discovery, contacts, clipboard, files, native actions)
 */
object PalomaMcpClients {

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    @Volatile
    private var lastIndexedElements: Map<Int, Pair<Int, Int>> = emptyMap()

    fun buildToolSchemas(): JSONArray {
        return JSONArray().apply {
            // 1. Memory & Orb & Web & Live Speech (6 tools)
            put(toolDef("speak", "Speak a short update or live narration aloud to Thomas WITHOUT ending your turn, so you can keep scrolling, tapping, or inspecting while talking. Use this when narrating a feed (e.g. Twitter/X, news) or giving live progress.", mapOf("text" to "Concise spoken sentence(s) in Thomas's language"), listOf("text")))
            put(toolDef("memory_recall", "Recall personal context, preferences, or past conversations from spark-memory (Hindsight).", mapOf("query" to "Search query"), listOf("query")))
            put(toolDef("memory_retain", "Store an important fact, decision, or note into spark-memory (Hindsight).", mapOf("content" to "Concise fact or summary to remember", "context" to "Optional category/context"), listOf("content")))
            put(toolDef("orb_start_mission", "Start a long-running autonomous Orb mission for coding, research, or infrastructure tasks.", mapOf("title" to "Short mission title", "prompt" to "Detailed instructions for Orb"), listOf("title", "prompt")))
            put(toolDef("orb_list_missions", "List active Orb missions and their current status.", emptyMap(), emptyList()))
            put(toolDef("web_search", "Search the live web for up-to-date facts, news, weather, or documentation.", mapOf("query" to "Web search query"), listOf("query")))

            // 2. Phone UI & Vision (7 tools)
            put(toolDef(
                "phone_screen",
                "Inspect the active phone screen. mode='tree' (default, fast) returns numbered UI elements [1],[2]... for phone_tap(index); mode='vision' attaches a screenshot; mode='both' does both.",
                mapOf("mode" to "Optional: 'tree' (default), 'vision', or 'both'", "comment" to "Optional 3-6 word status shown to user"),
                emptyList(),
            ))
            put(toolDef(
                "phone_tap",
                "Tap or long-press on the screen. Prefer 'index' (from phone_screen [1],[2]...) or 'query' (visible text) over raw (x,y).",
                mapOf(
                    "index" to "Element number from last phone_screen (e.g. '3')",
                    "query" to "Visible button/label text to match",
                    "x" to "Raw X coordinate (fallback)",
                    "y" to "Raw Y coordinate (fallback)",
                    "long_press" to "Optional: 'true' for 720ms long-press (e.g. download image)",
                    "comment" to "Optional 3-6 word status shown to user",
                ),
                emptyList(),
            ))
            put(toolDef(
                "phone_type",
                "Type text into the focused input field. Set submit='false' when typing a chat message before tapping Send.",
                mapOf(
                    "text" to "Text to type",
                    "submit" to "Optional: 'true' (default, presses Enter) or 'false'",
                    "comment" to "Optional 3-6 word status shown to user",
                ),
                listOf("text"),
            ))
            put(toolDef(
                "phone_gesture",
                "Perform a scroll, swipe, hardware key press, or brief wait.",
                mapOf(
                    "action" to "One of: scroll, swipe, key, wait",
                    "direction" to "For scroll: down, up, left, right",
                    "key" to "For key: back, home, enter, recent, volume_up, volume_down, media_play_pause",
                    "x1" to "For swipe: start X",
                    "y1" to "For swipe: start Y",
                    "x2" to "For swipe: end X",
                    "y2" to "For swipe: end Y",
                    "seconds" to "For wait: 0.5 to 4.0",
                    "comment" to "Optional 3-6 word status shown to user",
                ),
                listOf("action"),
            ))
            put(toolDef(
                "phone_open_app",
                "Open any installed Android app by name or package (fuzzy-matched dynamically; 'mail' opens Proton Mail).",
                mapOf("app" to "App name (e.g. Proton Mail, Telegram, Chrome, Spotify) or package name", "comment" to "Optional 3-6 word status shown to user"),
                listOf("app"),
            ))
            put(toolDef(
                "phone_open_url",
                "Open a URL directly on the active screen (https://, mailto:, tg://, tel:). Prefer this for web/YouTube searches.",
                mapOf("url" to "Full URL", "comment" to "Optional 3-6 word status shown to user"),
                listOf("url"),
            ))
            put(toolDef(
                "phone_take_photo",
                "Take a photo with the phone camera ('back' or 'front') and inspect it visually.",
                mapOf("lens" to "Optional: 'back' (default) or 'front'", "comment" to "Optional 3-6 word status shown to user"),
                emptyList(),
            ))

            // 3. Phone System & Context (2 unified tools)
            put(toolDef(
                "phone_context",
                "Read phone context: unread notifications, upcoming calendar (48h), contacts (by name), clipboard text, or recent downloaded/captured files.",
                mapOf(
                    "type" to "One of: notifications, calendar, contacts, clipboard, recent_files",
                    "query" to "Optional search query (used for contacts)",
                ),
                listOf("type"),
            ))
            put(toolDef(
                "sidesystem_exec",
                "Execute a shell command inside Thomas's on-device NixOS SideSystem container (/data/local/nixos) with full NixOS PATH (git, nix, curl, etc.).",
                mapOf(
                    "command" to "Shell command to run inside NixOS SideSystem",
                    "timeout_sec" to "Optional timeout in seconds (default 15, max 45)",
                    "comment" to "Optional 3-6 word status shown/spoken to user",
                ),
                listOf("command"),
            ))
            put(toolDef(
                "phone_system",
                "Execute instant native Android actions without opening Settings: timer, alarm, flashlight, volume, brightness, wifi, bluetooth, dnd, clipboard_set, compose_email (Proton Mail), share_file.",
                mapOf(
                    "action" to "One of: timer, alarm, flashlight, volume, brightness, wifi, bluetooth, dnd, clipboard_set, compose_email, share_file",
                    "value" to "Value: seconds for timer, HH:MM for alarm, on/off for toggles, 0-100%/up/down/mute for volume, 1-100% for brightness, text for clipboard_set",
                    "label" to "Optional label for timer/alarm",
                    "to" to "Recipient email for compose_email",
                    "subject" to "Subject for compose_email",
                    "body" to "Body for compose_email",
                    "path" to "File path for share_file",
                ),
                listOf("action"),
            ))
        }
    }

    fun describeToolStep(name: String, args: JSONObject): String {
        val comment = args.optString("comment", "").trim()
        if (comment.isNotEmpty()) return comment
        return when (name) {
            "phone_screen" -> if (args.optString("mode") == "vision") "Looking at screen…" else "Reading screen…"
            "phone_tap" -> {
                val q = args.optString("query").trim()
                val idx = args.optString("index").trim()
                when {
                    q.isNotEmpty() -> "Tapping '${q.take(24)}'…"
                    idx.isNotEmpty() -> "Tapping #$idx…"
                    else -> "Tapping screen…"
                }
            }
            "phone_type" -> "Typing '${args.optString("text").take(24)}'…"
            "phone_gesture" -> when (args.optString("action").lowercase(Locale.US)) {
                "scroll" -> "Scrolling ${args.optString("direction", "down")}…"
                "key" -> "Pressing ${args.optString("key", "back")}…"
                "wait" -> "Waiting…"
                else -> "Swiping screen…"
            }
            "phone_open_app" -> "Opening ${args.optString("app").take(20)}…"
            "phone_open_url" -> "Opening link…"
            "phone_take_photo" -> "Taking photo…"
            "phone_context" -> "Checking ${args.optString("type", "context")}…"
            "sidesystem_exec" -> "Running in SideSystem…"
            "phone_system" -> "Running ${args.optString("action", "system")}…"
            "speak" -> args.optString("text").trim().take(48).ifEmpty { "Speaking…" }
            "web_search" -> "Searching web…"
            "memory_recall" -> "Checking memory…"
            "memory_retain" -> "Saving to memory…"
            "orb_start_mission" -> "Starting Orb mission…"
            "orb_list_missions" -> "Checking Orb missions…"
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
            "speak" -> {
                val spoken = args.optString("text").trim()
                if (spoken.isNotEmpty()) {
                    PalomaHarness.enqueueSpokenUpdate(context, spoken)
                    PalomaToolOutcome("Spoken aloud to Thomas (non-blocking). Continue your next action.")
                } else {
                    PalomaToolOutcome("Nothing to speak.")
                }
            }
            "memory_recall" -> PalomaToolOutcome(hindsightRecall(secrets, args.optString("query")))
            "memory_retain" -> PalomaToolOutcome(hindsightRetain(secrets, args.optString("content"), args.optString("context", "paloma-razr")))
            "orb_start_mission" -> PalomaToolOutcome(orbStartMission(secrets, args.optString("title"), args.optString("prompt")))
            "orb_list_missions" -> PalomaToolOutcome(orbListMissions(secrets))
            "web_search" -> PalomaToolOutcome(webSearch(secrets, args.optString("query")))

            "phone_screen" -> {
                val mode = args.optString("mode", "tree").trim().lowercase(Locale.US)
                val tree = if (mode != "vision") phoneGetIndexedScreenTree(context) else ""
                val img = if (mode == "vision" || mode == "both") captureScreenDataUrl(context) else null
                val out = when (mode) {
                    "vision" -> if (img != null) "Captured visual screenshot (attached)." else "Screenshot failed; try mode='tree'."
                    "both" -> if (img != null) "$tree\n\n(Visual screenshot also attached.)" else tree
                    else -> tree
                }
                PalomaToolOutcome(out, triggeredPhoneControl = true, imageDataUrl = img)
            }

            "phone_tap" -> executePhoneTap(context, args)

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
                PalomaToolOutcome("Typed '$rawText'$suffix on display $d.", triggeredPhoneControl = true)
            }

            "phone_gesture" -> executePhoneGesture(context, args)

            "phone_open_app" -> {
                val d = activeDisplayId(context)
                PalomaToolOutcome(
                    PalomaPhoneSystemMcp.resolveAndOpenApp(context, args.optString("app"), d),
                    triggeredPhoneControl = true,
                )
            }

            "phone_open_url" -> PalomaToolOutcome(phoneOpenUrl(context, args.optString("url")), triggeredPhoneControl = true)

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

            "phone_context" -> PalomaToolOutcome(
                PalomaPhoneSystemMcp.readContext(context, args.optString("type"), args.optString("query"))
            )

            "sidesystem_exec" -> {
                val cmd = args.optString("command").trim()
                val timeoutSec = args.optString("timeout_sec", "15").toIntOrNull()?.coerceIn(3, 45) ?: 15
                if (cmd.isEmpty()) {
                    PalomaToolOutcome("Empty SideSystem command.")
                } else {
                    val out = runRootCapture(sideSystemCommand(cmd, timeoutSec)).trim()
                    PalomaToolOutcome(out.ifBlank { "(no output)" }.take(2400))
                }
            }

            "phone_system" -> {
                val action = args.optString("action")
                val d = activeDisplayId(context)
                val isUiAction = action.lowercase(Locale.US) in listOf("compose_email", "share_file")
                PalomaToolOutcome(
                    PalomaPhoneSystemMcp.runSystemAction(context, action, args, d),
                    triggeredPhoneControl = isUiAction,
                )
            }

            else -> PalomaToolOutcome("Unknown tool: $name")
        }
    }

    /** Runs [cmd] in the live SideSystem container, or in its root filesystem while it is stopped. */
    internal fun sideSystemCommand(cmd: String, timeoutSec: Int): String {
        val base = "/data/local/nixos"
        val path = "/run/current-system/sw/bin:/nix/var/nix/profiles/system/sw/bin:/nix/var/nix/profiles/default/bin:/usr/bin:/bin"
        val script = "'" + "export PATH=$path HOME=/root; $cmd".replace("'", "'\\''") + "'"
        val container = "$base/bin/droidspaces --name=razr run /bin/sh -c"
        return "if $container 'echo ok' 2>/dev/null | grep -q ok; " +
            "then timeout $timeoutSec $container $script 2>&1; " +
            "else timeout $timeoutSec chroot $base/rootfs /bin/sh -c $script 2>&1; fi"
    }

    private fun executePhoneTap(context: Context, args: JSONObject): PalomaToolOutcome {
        val d = activeDisplayId(context)
        val longPress = args.optString("long_press", "false").trim().lowercase(Locale.US) in listOf("true", "1", "yes")
        val idx = args.optString("index", "").trim().toIntOrNull()
        val query = args.optString("query", "").trim()

        var targetX: Int? = null
        var targetY: Int? = null
        var label = ""
        var beforeTree: String? = null

        if (idx != null) {
            val pt = lastIndexedElements[idx]
            if (pt != null) {
                targetX = pt.first
                targetY = pt.second
                label = "#$idx"
                beforeTree = phoneGetRawScreenTree(context)
            } else {
                return PalomaToolOutcome("Index #$idx not in cache. Call phone_screen first.", triggeredPhoneControl = true)
            }
        } else if (query.isNotEmpty()) {
            val tree = phoneGetRawScreenTree(context)
            beforeTree = tree
            val tapRegex = Regex("""tap (\d+),(\d+)""")
            val fallbackRegex = Regex("""\b(\d+),(\d+)\b""")
            val matchedLine = tree.lineSequence().firstOrNull { it.contains(query, ignoreCase = true) && (tapRegex.containsMatchIn(it) || fallbackRegex.containsMatchIn(it)) }
            val match = matchedLine?.let { tapRegex.find(it) ?: fallbackRegex.find(it) }
            if (match != null) {
                targetX = match.groupValues[1].toInt()
                targetY = match.groupValues[2].toInt()
                label = "'$query'"
            } else {
                return PalomaToolOutcome("Could not find element matching '$query'. Try phone_screen or scroll.", triggeredPhoneControl = true)
            }
        } else if (args.has("x") && args.has("y")) {
            targetX = args.optInt("x", 0)
            targetY = args.optInt("y", 0)
            label = "($targetX, $targetY)"
        } else {
            return PalomaToolOutcome("Provide index, query, or (x, y) to phone_tap.", triggeredPhoneControl = true)
        }

        val x = targetX
        val y = targetY
        val svc = de.mm20.launcher2.ui.starship.MonolithCoverRedirectService.instance
        if (longPress) {
            val ok = svc?.clickNodeAt(d, x, y, longPress = true) == true ||
                svc?.dispatchSwipeGesture(d, x.toFloat(), y.toFloat(), x.toFloat(), y.toFloat(), 720L) == true
            if (!ok) runRoot("input -d $d swipe $x $y $x $y 720")
            Thread.sleep(450L)
            val afterTree = phoneGetIndexedScreenTree(context)
            return PalomaToolOutcome("Long-pressed $label at ($x, $y) on display $d.\n\n$afterTree", triggeredPhoneControl = true)
        } else {
            val ok = svc?.clickNodeAt(d, x, y, longPress = false) == true ||
                svc?.dispatchTapGesture(d, x.toFloat(), y.toFloat()) == true
            if (!ok) runRoot("input -d $d tap $x $y")
            Thread.sleep(400L)
            val afterRaw = phoneGetRawScreenTree(context)
            val changed = beforeTree == null || afterRaw != beforeTree
            val afterIndexed = phoneGetIndexedScreenTree(context)
            val statusNote = if (changed) "Screen updated:" else "WARNING: screen unchanged (try a different element or scroll)."
            return PalomaToolOutcome(
                if (changed) "Tapped $label at ($x, $y). $statusNote\n\n$afterIndexed"
                else "Tapped $label at ($x, $y). $statusNote",
                triggeredPhoneControl = true,
            )
        }
    }

    private fun executePhoneGesture(context: Context, args: JSONObject): PalomaToolOutcome {
        val action = args.optString("action", "scroll").trim().lowercase(Locale.US)
        val d = activeDisplayId(context)
        return when (action) {
            "scroll" -> {
                val dir = args.optString("direction", "down").lowercase(Locale.US)
                val beforeTree = phoneGetRawScreenTree(context)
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
                Thread.sleep(400L)
                val afterRaw = phoneGetRawScreenTree(context)
                val changed = afterRaw != beforeTree
                val afterIndexed = phoneGetIndexedScreenTree(context)
                val note = if (changed) "Screen updated:\n\n$afterIndexed" else "WARNING: screen unchanged."
                PalomaToolOutcome("Scrolled $dir on display $d. $note", triggeredPhoneControl = true)
            }
            "swipe" -> {
                val x1 = args.optInt("x1")
                val y1 = args.optInt("y1")
                val x2 = args.optInt("x2")
                val y2 = args.optInt("y2")
                runRoot("input -d $d swipe $x1 $y1 $x2 $y2 260")
                PalomaToolOutcome("Swiped ($x1,$y1)->($x2,$y2) on display $d.", triggeredPhoneControl = true)
            }
            "key" -> {
                val key = args.optString("key", "back").lowercase(Locale.US)
                val t0 = android.os.SystemClock.elapsedRealtime()
                val a11yOk = de.mm20.launcher2.ui.starship.MonolithCoverRedirectService.instance
                    ?.performKeyAction(key) == true
                if (!a11yOk) {
                    val keyCode = when (key) {
                        "home" -> 3
                        "enter" -> 66
                        "recent" -> 187
                        "volume_up" -> 24
                        "volume_down" -> 25
                        "media_play_pause" -> 85
                        else -> 4
                    }
                    runRoot("input -d $d keyevent $keyCode")
                }
                val ms = android.os.SystemClock.elapsedRealtime() - t0
                android.util.Log.d("PalomaBench", "key($key) via=${if (a11yOk) "a11y" else "su"} ${ms}ms")
                PalomaToolOutcome("Pressed $key on display $d.", triggeredPhoneControl = true)
            }
            "wait" -> {
                val secs = args.optDouble("seconds", 1.5).coerceIn(0.5, 4.0)
                Thread.sleep((secs * 1000.0).toLong())
                PalomaToolOutcome("Waited ${secs}s.", triggeredPhoneControl = true)
            }
            else -> PalomaToolOutcome("Unknown gesture action '$action'.", triggeredPhoneControl = true)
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
                val txt = resp.body.string()
                if (!resp.isSuccessful) "Hindsight recall HTTP ${resp.code}: ${txt.take(180)}"
                else txt.take(2400)
            }
        } catch (t: Throwable) {
            "Hindsight recall unavailable: ${t.message?.take(100)}"
        }
    }

    const val RETAIN_OK = "Archived to spark-memory."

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
                if (resp.isSuccessful) RETAIN_OK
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
                val txt = resp.body.string()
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
                val txt = resp.body.string()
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
                val txt = resp.body.string()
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

    // --- 4. Phone Screen & Camera ---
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

    private fun phoneGetIndexedScreenTree(context: Context): String {
        val raw = phoneGetRawScreenTree(context)
        val tapRegex = Regex("""tap (\d+),(\d+)""")
        val fallbackRegex = Regex("""\b(\d+),(\d+)\b""")
        val indexed = mutableMapOf<Int, Pair<Int, Int>>()
        val out = StringBuilder()
        var nextIdx = 1
        for (line in raw.lineSequence()) {
            val m = tapRegex.find(line) ?: fallbackRegex.find(line)
            if (m != null) {
                val x = m.groupValues[1].toInt()
                val y = m.groupValues[2].toInt()
                indexed[nextIdx] = x to y
                out.append("[$nextIdx] ").append(line).append('\n')
                nextIdx++
            } else {
                out.append(line).append('\n')
            }
        }
        lastIndexedElements = indexed
        return out.toString().trim()
    }

    private fun phoneGetRawScreenTree(context: Context): String {
        return try {
            val d = activeDisplayId(context)
            val a11ySvc = de.mm20.launcher2.ui.starship.MonolithCoverRedirectService.instance
            val a11yTree = a11ySvc?.dumpDisplayTree(d).orEmpty()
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
                return if (top.isNotBlank()) "Display $d active:\n$top" else "Unable to dump screen tree on display $d."
            }
            val regex = Regex("""text="([^"]*)"[^>]*content-desc="([^"]*)"[^>]*clickable="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]" """)
            val lines = mutableListOf<String>()
            for (m in regex.findAll(xml)) {
                val t = m.groupValues[1]
                val desc = m.groupValues[2]
                val c = m.groupValues[3]
                if (t.isNotBlank() || desc.isNotBlank() || c == "true") {
                    val label = listOf(t, desc).filter { it.isNotBlank() }.joinToString(" / ")
                    val cx = (m.groupValues[4].toInt() + m.groupValues[6].toInt()) / 2
                    val cy = (m.groupValues[5].toInt() + m.groupValues[7].toInt()) / 2
                    if (label.isNotBlank()) lines.add("$label @ $cx,$cy")
                }
                if (lines.size >= 40) break
            }
            if (lines.isEmpty()) "Screen has no labeled interactive nodes." else lines.joinToString("\n")
        } catch (t: Throwable) {
            "Screen tree error: ${t.message?.take(80)}"
        }
    }

    private fun captureScreenDataUrl(context: Context): String? {
        return try {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val d = activeDisplayId(context)
            // Primary (~50-90ms): GPU HardwareBuffer capture via AccessibilityService (zero su, zero PNG, zero disk)
            val gpuJpeg = de.mm20.launcher2.ui.starship.MonolithCoverRedirectService.instance
                ?.captureDisplayScreenshotJpeg(d, 540)
            if (gpuJpeg != null && gpuJpeg.size > 1000) {
                val ms = android.os.SystemClock.elapsedRealtime() - t0
                android.util.Log.d("PalomaBench", "captureScreenDataUrl GPU a11y display=$d ${ms}ms (${gpuJpeg.size}B)")
                val b64 = android.util.Base64.encodeToString(gpuJpeg, android.util.Base64.NO_WRAP)
                return "data:image/jpeg;base64,$b64"
            }

            // Fallback: rooted screencap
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
            "Opened $url on display $d."
        } catch (t: Throwable) {
            "Failed to open URL: ${t.message?.take(60)}"
        }
    }

    fun runRoot(cmd: String) {
        try {
            Runtime.getRuntime().exec(arrayOf("su", "-c", cmd)).waitFor()
        } catch (_: Throwable) {
        }
    }

    fun runRootCapture(cmd: String): String {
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
