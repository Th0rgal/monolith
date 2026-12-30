package de.mm20.launcher2.ui.starship.relay

data class RelayEditVersion(
    val body: String,
    val timestamp: Long,
)

/**
 * Pure-Kotlin edit-history serialization and conservative edit detection for Signal,
 * Telegram, and WhatsApp messages (zero Android runtime dependencies so JVM unit tests run cleanly).
 */
internal object RelayEdits {
    // Signal gateway IDs contain the conversation and millisecond send time.
    // Native edits only identify the target second, so callers must require a unique match.
    fun signalTargetGlob(eventId: String, targetMs: Long): String? {
        val match = Regex("""(sg:-?[0-9]+:)[0-9]+:edit:[0-9]+""").matchEntire(eventId) ?: return null
        return match.groupValues[1] + (targetMs / 1000) + "[0-9][0-9][0-9]"
    }

    const val EDIT_WINDOW_MS = 15L * 60L * 1000L
    const val SAME_TS_TOLERANCE_MS = 2_500L
    private const val MAX_HISTORY_VERSIONS = 10

    /**
     * Conservative heuristic determining whether [newerBody] from the same sender on the same
     * channel is an edit of [olderBody] rather than a separate follow-up message.
     */
    fun isLikelyEditOf(
        olderBody: String,
        newerBody: String,
        deltaMs: Long,
    ): Boolean {
        val oldTrim = olderBody.trim()
        val newTrim = newerBody.trim()
        if (oldTrim.isEmpty() || newTrim.isEmpty()) return false
        if (oldTrim == newTrim) return false

        // Same notification timestamp updated in-place by Android MessagingStyle
        if (deltaMs in -SAME_TS_TOLERANCE_MS..SAME_TS_TOLERANCE_MS) {
            return true
        }
        if (deltaMs < 0L || deltaMs > EDIT_WINDOW_MS) return false

        val a = oldTrim.replace(Regex("\\s+"), " ").lowercase()
        val b = newTrim.replace(Regex("\\s+"), " ").lowercase()
        if (a == b) return false

        val minLen = minOf(a.length, b.length)
        val maxLen = maxOf(a.length, b.length)
        if (minLen < 12) return false

        // 1. Direct prefix relationship (e.g. stripping URL query params `?a=...` or appending a word)
        if ((a.startsWith(b) || b.startsWith(a)) && minLen.toDouble() / maxLen.toDouble() >= 0.65) {
            return true
        }

        // 2. Common prefix + common suffix covering >= 68% of the longer text (typo / mid-sentence edit)
        var prefix = 0
        while (prefix < minLen && a[prefix] == b[prefix]) prefix++
        var suffix = 0
        val remA = a.length - prefix
        val remB = b.length - prefix
        val maxSuffix = minOf(remA, remB)
        while (suffix < maxSuffix && a[a.length - 1 - suffix] == b[b.length - 1 - suffix]) suffix++
        val preserved = prefix + suffix
        if (preserved >= 10 && preserved.toDouble() / maxLen.toDouble() >= 0.68) {
            return true
        }

        // 3. High word-set overlap (>= 4 shared words and Jaccard >= 0.72)
        val wordsA = a.split(' ').filter { it.length >= 2 }.toSet()
        val wordsB = b.split(' ').filter { it.length >= 2 }.toSet()
        if (wordsA.size >= 4 && wordsB.size >= 4) {
            val shared = wordsA.intersect(wordsB).size
            val union = wordsA.union(wordsB).size
            if (shared >= 4 && union > 0 && shared.toDouble() / union.toDouble() >= 0.72) {
                return true
            }
        }
        return false
    }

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
