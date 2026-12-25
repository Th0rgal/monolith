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

// WhatsApp uses one shared address for every author's Status updates.
internal const val WA_STATUS_JID = "status@broadcast"

internal fun isWhatsAppStatus(channel: RelayChannel, key: String): Boolean =
    channel == RelayChannel.WHATSAPP && key.trim().equals(WA_STATUS_JID, ignoreCase = true)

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

/**
 * Strips Unicode directional/isolate format characters (e.g. `\u2068`/`\u2069` from Signal),
 * normalizes non-breaking spaces (`\u00A0`, `\u202F`), collapses whitespace, and trims
 * WhatsApp's leading `~ ` pushname marker.
 */
internal fun sanitizeDisplayName(raw: String): String {
    if (raw.isEmpty()) return ""
    val sb = StringBuilder(raw.length)
    for (ch in raw) {
        when {
            ch == '\u00A0' || ch == '\u202F' -> sb.append(' ')
            Character.getType(ch) == Character.FORMAT.toInt() -> Unit
            else -> sb.append(ch)
        }
    }
    var cleaned = sb.toString().trim().replace(Regex("\\s+"), " ")
    if (cleaned.startsWith("~ ")) {
        cleaned = cleaned.removePrefix("~ ").trim()
    } else if (cleaned.startsWith("~") && cleaned.length > 1 && cleaned[1].isLetter()) {
        cleaned = cleaned.substring(1).trim()
    }
    return cleaned
}

private val OTP_BODY_REGEX = Regex(
    "(?:\\b(?:otp|code|verification|verify|passcode|pin|2fa|security code|code de v[eé]rification|code de s[eé]curit[eé]|ne le partagez)\\b|\\b\\d{4,8}\\b)",
    RegexOption.IGNORE_CASE,
)

/**
 * Heuristic identifying transactional / OTP / short-code SMS threads (e.g. `38601`, `888`,
 * `AUTHMSG`, `Curve`, `Revolut`, `Amazon`) so they can be tucked under the Alerts filter
 * instead of cluttering personal conversations.
 */
internal fun isTransactionalSmsSender(
    displayName: String,
    identities: List<RelayIdentity>,
    lastMessageBody: String?,
): Boolean {
    if (identities.isEmpty() || identities.any { it.channel != RelayChannel.SMS }) return false
    val name = sanitizeDisplayName(displayName)
    if (name.isEmpty()) return false

    // Short numeric codes (e.g. 38601, 888, 36044)
    val digitsOnly = name.filter { it.isDigit() }
    val hasLetters = name.any { it.isLetter() }
    if (!hasLetters && digitsOnly.length in 3..6) return true

    // Alphanumeric SMS sender ID (no real 8+ digit phone number on any identity)
    val hasPhoneDigits = identities.any { id ->
        normalizePhoneDigits(id.phoneOrHandle).length >= RELAY_MIN_MATCH_DIGITS ||
            normalizePhoneDigits(id.conversationKey).length >= RELAY_MIN_MATCH_DIGITS ||
            normalizePhoneDigits(id.externalKey).length >= RELAY_MIN_MATCH_DIGITS
    }
    if (!hasPhoneDigits) {
        // Uppercase brand/service code (AUTHMSG, ORANGE, etc.) or single-word service without spaces
        val looksLikeSenderId = name.all { it.isLetterOrDigit() || it in "-_." } &&
            (!name.contains(' ')) &&
            (name == name.uppercase() || lastMessageBody.orEmpty().let { OTP_BODY_REGEX.containsMatchIn(it) })
        if (looksLikeSenderId) return true
        // Even with spaces, if there's no phone number at all on an SMS identity, it's a carrier alphanumeric sender ID
        if (identities.all { id ->
                id.conversationKey.any { it.isLetter() } && normalizePhoneDigits(id.conversationKey).length < RELAY_MIN_MATCH_DIGITS
            }
        ) {
            return true
        }
    }
    return false
}

internal fun RelayContact.matchesContactQuery(query: String): Boolean {
    val term = query.trim()
    val digits = if (term.none(Char::isLetter)) normalizePhoneDigits(term) else ""
    return term.isEmpty() || displayName.contains(term, ignoreCase = true) || identities.any {
        it.rawTitle.contains(term, ignoreCase = true) ||
            it.phoneOrHandle.contains(term, ignoreCase = true) ||
            (digits.isNotEmpty() && normalizePhoneDigits(it.phoneOrHandle).contains(digits))
    }
}

private val smsNumberPattern = Regex("""\+?[0-9][0-9 ().-]*""")

/** Only parse phone fields and known phone address formats. Account IDs also contain digits. */
internal fun directSmsNumber(identity: RelayIdentity): String? {
    val keys = listOf(identity.externalKey, identity.conversationKey).map { it.trim().lowercase() }
    if (keys.any { it.endsWith("@g.us") || it.endsWith("@broadcast") || it.endsWith("@newsletter") ||
            it.startsWith("group:") || it.startsWith("tg:-") || it.startsWith("ndid_-") ||
            it.startsWith("did_-") || (identity.channel == RelayChannel.TELEGRAM && it.startsWith("-"))
        }) return null

    fun number(value: String, international: Boolean): String? {
        val raw = value.trim()
        if (!smsNumberPattern.matches(raw)) return null
        val digits = raw.filter(Char::isDigit)
        if (digits.length !in RELAY_MIN_MATCH_DIGITS..15) return null
        return if ((international || raw.startsWith('+')) && !digits.startsWith('0')) "+$digits" else digits
    }

    if (identity.channel == RelayChannel.WHATSAPP) {
        keys.firstOrNull { it.endsWith("@s.whatsapp.net") }?.let {
            return number(it.substringBefore('@').substringBefore(':'), true)
        }
    }
    if (identity.channel == RelayChannel.SIGNAL) {
        keys.firstOrNull { it.startsWith('+') }?.let { return number(it, true) }
    }
    val raw = identity.phoneOrHandle.trim()
    val candidate = number(raw, identity.channel != RelayChannel.SMS)
        ?: identity.rawTitle.takeIf { it.trim().startsWith('+') }?.let { number(it, true) }
        ?: return null
    // Older builds sometimes stored the digits stripped from a UUID, Telegram ID or WA LID.
    if (identity.channel != RelayChannel.SMS && keys.any { key ->
            val opaque = key.endsWith("@lid") || identity.channel == RelayChannel.TELEGRAM ||
                (identity.channel == RelayChannel.SIGNAL && !key.startsWith('+'))
            opaque && key.filter(Char::isDigit) == candidate.removePrefix("+")
        }) return null
    return candidate
}

/** Composer-only routes. Opening a chat must not create an empty SMS thread. */
internal fun RelayContact.replyIdentities(): List<RelayIdentity> {
    val canonical = RelayStore.canonicalIdentitiesByChannel(identities, lastMessage)
    val routes = canonical.toMutableList()
    val seen = mutableSetOf<String>()
    for (id in canonical + identities) {
        if (id.channel != RelayChannel.SMS) continue
        val phone = directSmsNumber(id) ?: continue
        if (seen.add(phone.removePrefix("+")) && id !in canonical) routes.add(id)
    }
    for (id in identities) {
        if (id.channel == RelayChannel.SMS) continue
        val phone = directSmsNumber(id) ?: continue
        val key = phone.removePrefix("+")
        if (seen.add(key)) routes.add(RelayIdentity(
            id = -id.id, contactId = this.id, channel = RelayChannel.SMS,
            conversationKey = key, rawTitle = displayName, phoneOrHandle = phone, externalKey = key,
        ))
    }
    return routes
}
