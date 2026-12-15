package de.mm20.launcher2.ui.starship.relay

data class RelayEditVersion(
    val body: String,
    val timestamp: Long,
)

/**
 * Pure-Kotlin edit-history serialization for Signal,
 * Telegram, and WhatsApp messages (zero Android runtime dependencies so JVM unit tests run cleanly).
 */
internal object RelayEdits {
    private const val MAX_HISTORY_VERSIONS = 10

    /** Appends [oldBody] at [oldTimestamp] to [existing] unless it duplicates the latest entry. */
    fun appendVersion(
        existing: List<RelayEditVersion>,
        oldBody: String,
        oldTimestamp: Long,
    ): List<RelayEditVersion> {
        val clean = oldBody.trim()
        if (clean.isEmpty()) return existing
        if (existing.lastOrNull()?.body == clean) return existing
        return (existing + RelayEditVersion(body = clean, timestamp = oldTimestamp))
            .takeLast(MAX_HISTORY_VERSIONS)
    }

    fun serializeHistory(versions: List<RelayEditVersion>): String? {
        if (versions.isEmpty()) return null
        val sb = StringBuilder("[")
        versions.forEachIndexed { idx, v ->
            if (idx > 0) sb.append(',')
            sb.append("{\"ts\":")
            sb.append(v.timestamp)
            sb.append(",\"body\":\"")
            sb.append(escapeJson(v.body))
            sb.append("\"}")
        }
        sb.append(']')
        return sb.toString()
    }

    fun parseHistory(raw: String?): List<RelayEditVersion> {
        val s = raw?.trim().orEmpty()
        if (s.length < 2 || !s.startsWith("[")) return emptyList()
        val out = mutableListOf<RelayEditVersion>()
        var i = 1
        while (i < s.length) {
            while (i < s.length && (s[i] == ' ' || s[i] == ',' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
            if (i >= s.length || s[i] == ']') break
            if (s[i] != '{') break
            i++ // skip '{'
            var ts = 0L
            var body = ""
            while (i < s.length) {
                while (i < s.length && (s[i] == ' ' || s[i] == ',' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
                if (i >= s.length || s[i] == '}') {
                    if (i < s.length) i++
                    break
                }
                if (s[i] != '"') break
                val (key, nextAfterKey) = readJsonString(s, i) ?: return out
                i = nextAfterKey
                while (i < s.length && (s[i] == ' ' || s[i] == ':')) i++
                if (key == "ts") {
                    val startNum = i
                    while (i < s.length && (s[i].isDigit() || s[i] == '-')) i++
                    ts = s.substring(startNum, i).toLongOrNull() ?: 0L
                } else if (key == "body" && i < s.length && s[i] == '"') {
                    val (valStr, nextAfterVal) = readJsonString(s, i) ?: return out
                    body = valStr
                    i = nextAfterVal
                } else {
                    // Skip unknown value conservatively
                    if (i < s.length && s[i] == '"') {
                        val (_, nextAfterVal) = readJsonString(s, i) ?: return out
                        i = nextAfterVal
                    } else {
                        while (i < s.length && s[i] != ',' && s[i] != '}') i++
                    }
                }
            }
            if (body.isNotEmpty()) {
                out.add(RelayEditVersion(body = body, timestamp = ts))
            }
        }
        return out
    }

    private fun escapeJson(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (ch in s) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u%04x".format(ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        return sb.toString()
    }

    private fun readJsonString(s: String, startQuoteIdx: Int): Pair<String, Int>? {
        if (startQuoteIdx >= s.length || s[startQuoteIdx] != '"') return null
        val sb = StringBuilder()
        var i = startQuoteIdx + 1
        while (i < s.length) {
            val ch = s[i]
            if (ch == '"') {
                return sb.toString() to (i + 1)
            }
            if (ch == '\\' && i + 1 < s.length) {
                i++
                when (val esc = s[i]) {
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> if (i + 4 < s.length) {
                        val hex = s.substring(i + 1, i + 5)
                        hex.toIntOrNull(16)?.let { sb.append(it.toChar()) }
                        i += 4
                    }
                    else -> sb.append(esc)
                }
            } else {
                sb.append(ch)
            }
            i++
        }
        return null
    }
}
