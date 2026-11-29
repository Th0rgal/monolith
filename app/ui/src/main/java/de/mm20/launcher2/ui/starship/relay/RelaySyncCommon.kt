package de.mm20.launcher2.ui.starship.relay

import android.content.Context
import de.mm20.launcher2.ui.starship.paloma.PalomaConfig
import java.net.HttpURLConnection
import java.net.URI
import kotlin.random.Random
import kotlinx.coroutines.delay
import org.json.JSONObject

internal const val RELAY_DEFAULT_BASE_URL = "https://memory.thomas.md"
internal const val RELAY_HTTP_CONNECT_TIMEOUT_MS = 5_000
internal const val RELAY_HTTP_READ_TIMEOUT_MS = 15_000
internal const val RELAY_SYNC_JITTER_MIN_MS = 250L
internal const val RELAY_SYNC_JITTER_MAX_MS = 750L
internal const val RELAY_SYNC_LIST_LIMIT = 200
internal const val RELAY_MS_THRESHOLD = 100_000_000_000L
internal const val RELAY_MIN_MATCH_DIGITS = 8

internal data class RelayGatewayConfig(
    val baseUrl: String,
    val token: String,
)

internal object RelayGateway {
    fun loadConfig(context: Context): RelayGatewayConfig? {
        val secrets = PalomaConfig.load(context)
        val token = secrets.hindsightApiKey.ifBlank { secrets.orbrouterApiKey }.trim()
        if (token.isBlank()) return null
        val baseUrl = secrets.hindsightUrl.ifBlank { RELAY_DEFAULT_BASE_URL }.trimEnd('/')
        return RelayGatewayConfig(baseUrl = baseUrl, token = token)
    }

    fun openGet(url: String, token: String, acceptJson: Boolean = false): HttpURLConnection {
        return (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = RELAY_HTTP_CONNECT_TIMEOUT_MS
            readTimeout = RELAY_HTTP_READ_TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer $token")
            if (acceptJson) {
                setRequestProperty("Accept", "application/json")
            }
        }
    }

    fun openPost(url: String, token: String): HttpURLConnection {
        return (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = RELAY_HTTP_CONNECT_TIMEOUT_MS
            readTimeout = RELAY_HTTP_READ_TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
            doOutput = false
        }
    }

    suspend fun jitterDelay() {
        delay(Random.nextLong(RELAY_SYNC_JITTER_MIN_MS, RELAY_SYNC_JITTER_MAX_MS + 1L))
    }
}

/**
 * Returns true if [raw] looks like an opaque Base64 hash (such as WhatsApp's 44-char SHA-256 `sbn.tag`),
 * so we never extract random digits from it and misinterpret them as a phone number.
 */
internal fun looksLikeBase64Hash(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.length < 32 || trimmed.contains('@') || trimmed.contains(' ')) return false
    val hasLetter = trimmed.any { it.isLetter() }
    val hasBase64Char = trimmed.any { it == '/' || it == '+' || it == '=' }
    val isMostlyBase64 = trimmed.all { it.isLetterOrDigit() || it in "+/=_-" }
    return isMostlyBase64 && hasLetter && (hasBase64Char || trimmed.length in 40..48)
}

/** Strips any `@domain` and companion `:device` suffix, then retains only digits. */
internal fun normalizePhoneDigits(raw: String): String {
    if (looksLikeBase64Hash(raw)) return ""
    val beforeAt = raw.substringBefore('@')
    val userPart = if (raw.contains('@')) beforeAt.substringBefore(':') else beforeAt
    return userPart.filter { it.isDigit() }
}

/** Extracts the numeric chat ID from Telegram identifiers (`tg:12345`, `ndid_12345`, `-10012345`). */
internal fun extractTelegramChatId(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val stripped = when {
        trimmed.startsWith("tg:", ignoreCase = true) -> trimmed.substring(3)
        trimmed.startsWith("ndid_", ignoreCase = true) -> trimmed.substring(5)
        trimmed.startsWith("did_", ignoreCase = true) -> trimmed.substring(4)
        else -> trimmed
    }.removePrefix("-100").removePrefix("-")
    return if (stripped.length >= 5 && stripped.all { it.isDigit() }) stripped else null
}

/** Matches two digit strings on their trailing [RELAY_MIN_MATCH_DIGITS] digits. */
internal fun phoneDigitsMatch(a: String, b: String): Boolean {
    if (a.length < RELAY_MIN_MATCH_DIGITS || b.length < RELAY_MIN_MATCH_DIGITS) return false
    return a.takeLast(RELAY_MIN_MATCH_DIGITS) == b.takeLast(RELAY_MIN_MATCH_DIGITS)
}

internal fun normalizeToEpochMs(ts: Long): Long =
    if (ts >= RELAY_MS_THRESHOLD) ts else ts * 1000L

internal fun normalizeToUnixSeconds(ts: Long): Long =
    if (ts >= RELAY_MS_THRESHOLD) ts / 1000L else ts

internal fun JSONObject.optNonNullString(key: String): String =
    if (isNull(key)) "" else optString(key, "")
