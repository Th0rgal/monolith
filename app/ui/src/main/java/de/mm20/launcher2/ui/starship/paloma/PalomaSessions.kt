package de.mm20.launcher2.ui.starship.paloma

import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class PalomaModelOption(
    val id: String,
    val label: String,
    val subtitle: String,
)

object PalomaModels {
    const val DEFAULT_MODEL = "builtin/fast"
    const val OBLITERATED_MODEL = "obliterated"
    const val ASSISTANT_MODEL = "builtin/assistant"
    const val ERGO_MODEL = "ethereumfoundation/ergo"
    const val LOCAL_HERETIC_MODEL = "qwen4-35b-a3b-heretic-v3"

    val LOCAL_MODEL_ALIASES: Set<String> = setOf(
        "local",
        LOCAL_HERETIC_MODEL,
        "qwen4-35b-a3b-uncensored-heretic-v3",
        "heretic-v3",
        "qwen4-35b-a3b-linfer",
        "qwen4-35b-a3b-tri",
        "qwen4-35b-a3b",
        "qwen4-35b-a3b-engram",
        "ternary-bonsai-2.5-27b",
    )

    val OPTIONS: List<PalomaModelOption> = listOf(
        PalomaModelOption(DEFAULT_MODEL, "builtin/fast", "Fast router"),
        PalomaModelOption(ERGO_MODEL, "ergo", "Faster steps · images go to builtin/fast"),
        PalomaModelOption(OBLITERATED_MODEL, "obliterated", "Uncensored"),
        PalomaModelOption(ASSISTANT_MODEL, "builtin/assistant", "Assistant"),
        PalomaModelOption(LOCAL_HERETIC_MODEL, "heretic-v3 · local", "On-device lean-infer (:8090) · offline"),
    )

    /** Models whose cloud endpoint rejects image input and should route unseen images to [DEFAULT_MODEL]. */
    fun isTextOnly(model: String): Boolean = model.equals(ERGO_MODEL, ignoreCase = true)

    /** True when [model] targets the on-device Android-host `lean-infer` daemon (`127.0.0.1:8090`). */
    fun isLocalModel(model: String): Boolean {
        val m = model.trim().lowercase(java.util.Locale.ROOT)
        if (m.isEmpty()) return false
        return m in LOCAL_MODEL_ALIASES ||
            m.startsWith("local-npu/") ||
            m.startsWith("bonsai-local/") ||
            m.startsWith("lean-infer/") ||
            m.startsWith("linfer/")
    }

    fun normalize(raw: String?): String = raw?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_MODEL
}

data class PalomaSession(
    val id: String,
    val title: String,
    val model: String = PalomaModels.DEFAULT_MODEL,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val messages: List<PalomaMessage> = emptyList(),
) {
    fun toSummary(): PalomaSessionSummary = PalomaSessionSummary(
        id = id,
        title = title,
        model = model,
        updatedAtMs = updatedAtMs,
        messageCount = messages.size,
    )
}

data class PalomaSessionSummary(
    val id: String,
    val title: String,
    val model: String,
    val updatedAtMs: Long,
    val messageCount: Int,
)

/**
 * Local JSON-backed session store for Paloma conversations.
 *
 * - Each session persists its own message history and selected model (e.g. `builtin/fast` or `obliterated`).
 * - Quick voice mode resumes the most recent session if updated within [QUICK_MODE_RESUME_WINDOW_MS] (12h),
 *   otherwise starts a fresh session automatically.
 */
class PalomaSessionStore(
    private val file: File,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        const val FILE_NAME = "paloma_sessions.json"
        const val DEFAULT_TITLE = "New session"
        const val QUICK_MODE_RESUME_WINDOW_MS = 12L * 60L * 60L * 1000L
        const val MAX_SESSIONS = 50
        const val MAX_MESSAGES_PER_SESSION = 200

        fun deriveTitle(prompt: String): String {
            val cleaned = prompt.replace(Regex("\\s+"), " ").trim()
            if (cleaned.isEmpty()) return DEFAULT_TITLE
            return if (cleaned.length <= 44) cleaned else cleaned.take(43).trimEnd() + "…"
        }
    }

    private val sessions = mutableListOf<PalomaSession>()
    private var activeSessionId: String = ""
    private var loaded: Boolean = false

    @Synchronized
    fun ensureLoaded(): PalomaSession {
        if (!loaded) {
            loadFromDisk()
            loaded = true
        }
        return ensureActiveSessionLocked()
    }

    @Synchronized
    fun activeSession(): PalomaSession {
        ensureLoaded()
        return ensureActiveSessionLocked()
    }

    @Synchronized
    fun sessionsOrdered(): List<PalomaSession> {
        ensureLoaded()
        return sessions.sortedByDescending { it.updatedAtMs }
    }

    @Synchronized
    fun sessionSummaries(): List<PalomaSessionSummary> = sessionsOrdered().map { it.toSummary() }

    /**
     * Quick-mode entry point: resume the most recently active session if it was updated
     * within the last 12 hours; otherwise automatically start a new session.
     */
    @Synchronized
    fun prepareQuickModeSession(): PalomaSession {
        ensureLoaded()
        val now = clock()
        val latest = sessions.maxByOrNull { it.updatedAtMs }
        if (latest != null && now - latest.updatedAtMs <= QUICK_MODE_RESUME_WINDOW_MS) {
            if (activeSessionId != latest.id) {
                activeSessionId = latest.id
                saveToDiskLocked()
            }
            return latest
        }
        return createNewSessionLocked(model = PalomaModels.DEFAULT_MODEL, reuseIfEmpty = false)
    }

    @Synchronized
    fun createNewSession(model: String = PalomaModels.DEFAULT_MODEL): PalomaSession {
        ensureLoaded()
        return createNewSessionLocked(model = PalomaModels.normalize(model), reuseIfEmpty = true)
    }

    @Synchronized
    fun selectSession(sessionId: String): PalomaSession? {
        ensureLoaded()
        val found = sessions.firstOrNull { it.id == sessionId } ?: return null
        if (activeSessionId != found.id) {
            activeSessionId = found.id
            saveToDiskLocked()
        }
        return found
    }

    @Synchronized
    fun deleteSession(sessionId: String): PalomaSession {
        ensureLoaded()
        sessions.removeAll { it.id == sessionId }
        val next = if (activeSessionId == sessionId || sessions.none { it.id == activeSessionId }) {
            val fallback = sessions.maxByOrNull { it.updatedAtMs }
            if (fallback != null) {
                activeSessionId = fallback.id
                fallback
            } else {
                createNewSessionLocked(model = PalomaModels.DEFAULT_MODEL, reuseIfEmpty = false)
            }
        } else {
            ensureActiveSessionLocked()
        }
        saveToDiskLocked()
        return next
    }

    @Synchronized
    fun setActiveModel(model: String): PalomaSession {
        ensureLoaded()
        val normalized = PalomaModels.normalize(model)
        val cur = ensureActiveSessionLocked()
        if (cur.model == normalized) return cur
        val updated = cur.copy(model = normalized)
        replaceSessionLocked(updated)
        saveToDiskLocked()
        return updated
    }

    @Synchronized
    fun appendMessage(message: PalomaMessage): PalomaSession {
        ensureLoaded()
        val cur = ensureActiveSessionLocked()
        val now = clock()
        val nextTitle = if ((cur.title.isBlank() || cur.title == DEFAULT_TITLE) && message.role == "user") {
            val seed = message.text.ifBlank {
                val first = message.attachments.firstOrNull()
                when {
                    first == null -> ""
                    first.isImage -> "Photo · ${first.displayName}"
                    else -> "File · ${first.displayName}"
                }
            }
            deriveTitle(seed)
        } else {
            cur.title
        }
        val nextMessages = (cur.messages + message).takeLast(MAX_MESSAGES_PER_SESSION)
        val updated = cur.copy(
            title = nextTitle,
            updatedAtMs = now,
            messages = nextMessages,
        )
        replaceSessionLocked(updated)
        saveToDiskLocked()
        return updated
    }

    private fun createNewSessionLocked(model: String, reuseIfEmpty: Boolean): PalomaSession {
        if (reuseIfEmpty) {
            val cur = sessions.firstOrNull { it.id == activeSessionId }
            if (cur != null && cur.messages.isEmpty()) {
                val updated = cur.copy(model = model, updatedAtMs = clock())
                replaceSessionLocked(updated)
                saveToDiskLocked()
                return updated
            }
        }
        val now = clock()
        val created = PalomaSession(
            id = UUID.randomUUID().toString(),
            title = DEFAULT_TITLE,
            model = model,
            createdAtMs = now,
            updatedAtMs = now,
            messages = emptyList(),
        )
        sessions.add(0, created)
        activeSessionId = created.id
        pruneLocked()
        saveToDiskLocked()
        return created
    }

    private fun ensureActiveSessionLocked(): PalomaSession {
        val existing = sessions.firstOrNull { it.id == activeSessionId }
        if (existing != null) return existing
        val latest = sessions.maxByOrNull { it.updatedAtMs }
        if (latest != null) {
            activeSessionId = latest.id
            return latest
        }
        return createNewSessionLocked(model = PalomaModels.DEFAULT_MODEL, reuseIfEmpty = false)
    }

    private fun replaceSessionLocked(updated: PalomaSession) {
        val idx = sessions.indexOfFirst { it.id == updated.id }
        if (idx >= 0) {
            sessions[idx] = updated
        } else {
            sessions.add(0, updated)
        }
    }

    private fun pruneLocked() {
        if (sessions.size <= MAX_SESSIONS) return
        val keep = sessions
            .sortedByDescending { if (it.id == activeSessionId) Long.MAX_VALUE else it.updatedAtMs }
            .take(MAX_SESSIONS)
            .map { it.id }
            .toSet()
        sessions.removeAll { it.id !in keep }
    }

    private fun loadFromDisk() {
        sessions.clear()
        if (!file.exists()) return
        try {
            val root = JSONObject(file.readText())
            activeSessionId = root.optString("active_session_id", "")
            val arr = root.optJSONArray("sessions") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").ifBlank { UUID.randomUUID().toString() }
                val title = obj.optString("title", DEFAULT_TITLE).ifBlank { DEFAULT_TITLE }
                val model = PalomaModels.normalize(obj.optString("model", PalomaModels.DEFAULT_MODEL))
                val createdAtMs = obj.optLong("created_at_ms", clock())
                val updatedAtMs = obj.optLong("updated_at_ms", createdAtMs)
                val msgsArr = obj.optJSONArray("messages") ?: JSONArray()
                val msgs = mutableListOf<PalomaMessage>()
                for (j in 0 until msgsArr.length()) {
                    val m = msgsArr.optJSONObject(j) ?: continue
                    val toolsArr = m.optJSONArray("tools") ?: JSONArray()
                    val tools = mutableListOf<PalomaToolTrace>()
                    for (k in 0 until toolsArr.length()) {
                        val t = toolsArr.optJSONObject(k) ?: continue
                        tools.add(
                            PalomaToolTrace(
                                name = t.optString("name", ""),
                                summary = t.optString("summary", ""),
                            )
                        )
                    }
                    val attsArr = m.optJSONArray("attachments") ?: JSONArray()
                    val atts = mutableListOf<PalomaAttachment>()
                    for (k in 0 until attsArr.length()) {
                        val a = attsArr.optJSONObject(k) ?: continue
                        val localPath = a.optString("local_path", "")
                        if (localPath.isBlank()) continue
                        atts.add(
                            PalomaAttachment(
                                id = a.optString("id", "").ifBlank { UUID.randomUUID().toString() },
                                displayName = a.optString("display_name", "attachment"),
                                mimeType = a.optString("mime_type", "application/octet-stream"),
                                localPath = localPath,
                                sizeBytes = a.optLong("size_bytes", 0L),
                            )
                        )
                    }
                    msgs.add(
                        PalomaMessage(
                            id = m.optLong("id", System.nanoTime()),
                            role = m.optString("role", "user"),
                            text = m.optString("text", ""),
                            tools = tools,
                            attachments = atts,
                            timestampMs = m.optLong("timestamp_ms", updatedAtMs),
                        )
                    )
                }
                sessions.add(
                    PalomaSession(
                        id = id,
                        title = title,
                        model = model,
                        createdAtMs = createdAtMs,
                        updatedAtMs = updatedAtMs,
                        messages = msgs,
                    )
                )
            }
        } catch (_: Throwable) {
            sessions.clear()
            activeSessionId = ""
        }
    }

    private fun saveToDiskLocked() {
        try {
            val parent = file.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val arr = JSONArray()
            for (s in sessions.sortedByDescending { it.updatedAtMs }) {
                val msgsArr = JSONArray()
                for (m in s.messages) {
                    val toolsArr = JSONArray()
                    for (t in m.tools) {
                        toolsArr.put(
                            JSONObject()
                                .put("name", t.name)
                                .put("summary", t.summary)
                        )
                    }
                    val attsArr = JSONArray()
                    for (a in m.attachments) {
                        attsArr.put(
                            JSONObject()
                                .put("id", a.id)
                                .put("display_name", a.displayName)
                                .put("mime_type", a.mimeType)
                                .put("local_path", a.localPath)
                                .put("size_bytes", a.sizeBytes)
                        )
                    }
                    msgsArr.put(
                        JSONObject()
                            .put("id", m.id)
                            .put("role", m.role)
                            .put("text", m.text)
                            .put("timestamp_ms", m.timestampMs)
                            .put("tools", toolsArr)
                            .put("attachments", attsArr)
                    )
                }
                arr.put(
                    JSONObject()
                        .put("id", s.id)
                        .put("title", s.title)
                        .put("model", s.model)
                        .put("created_at_ms", s.createdAtMs)
                        .put("updated_at_ms", s.updatedAtMs)
                        .put("messages", msgsArr)
                )
            }
            val root = JSONObject()
                .put("active_session_id", activeSessionId)
                .put("sessions", arr)
            val tmp = File(parent, "${file.name}.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(root.toString())
                tmp.delete()
            }
        } catch (_: Throwable) {
        }
    }
}
