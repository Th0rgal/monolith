package de.mm20.launcher2.ui.starship.relay

/**
 * Pure, dependency-free classifier mapping incoming Relay notification text to structured
 * attachment metadata (`kind`, `ephemeral`, `state`).
 *
 * Matching rules (case-insensitive, trimmed; currently active for [RelayChannel.WHATSAPP],
 * while other channels stay `TEXT/NONE/FINAL` unless [hasNotificationImage] is `true`):
 *
 * | Pattern group | Language / Examples | Kind | Ephemeral | State |
 * |---|---|---|---|---|
 * | `EN_SENT_IMAGE` | `Sent a photo`, `Sent a sticker`, `Sent a view once photo` | `IMAGE` | `NONE` / `VIEW_ONCE` | `PLACEHOLDER` |
 * | `EN_SENT_VIDEO` | `Sent a video`, `Sent a view-once video` | `VIDEO` | `NONE` / `VIEW_ONCE` | `PLACEHOLDER` |
 * | `EN_SENT_AUDIO` | `Sent an audio message`, `Sent a voice message` | `AUDIO` | `NONE` / `VIEW_ONCE` | `PLACEHOLDER` |
 * | `EN_SENT_DOCUMENT` | `Sent a document` | `DOCUMENT` | `NONE` / `VIEW_ONCE` | `PLACEHOLDER` |
 * | `FR_SENT_IMAGE` | `a envoyé une photo`, `a envoyé un autocollant`, `a envoyé une photo éphémère` | `IMAGE` | `NONE` / `VIEW_ONCE` | `PLACEHOLDER` |
 * | `FR_SENT_VIDEO` | `a envoyé une vidéo`, `a envoyé une vidéo à vue unique` | `VIDEO` | `NONE` / `VIEW_ONCE` | `PLACEHOLDER` |
 * | `FR_SENT_AUDIO` | `a envoyé un message audio`, `a envoyé un message vocal` | `AUDIO` | `NONE` / `VIEW_ONCE` | `PLACEHOLDER` |
 * | `FR_SENT_DOCUMENT` | `a envoyé un document` | `DOCUMENT` | `NONE` / `VIEW_ONCE` | `PLACEHOLDER` |
 * | `SHORT_*` (with `①`, media emoji, or view-once wording) | `① Photo`, `① Vidéo`, `View once photo`, `Photo éphémère`, `Photo à vue unique`, `📷 Photo`, `🎤 Voice message (0:12)` | matching `Kind` | `VIEW_ONCE` / `NONE` | `PLACEHOLDER` |
 * | `hasNotificationImage == true` | Any channel / caption (preserves `VIEW_ONCE` on WA) | `IMAGE` | `NONE` / `VIEW_ONCE` | `AVAILABLE` |
 * | Everything else / null / blank | Normal chat messages | `TEXT` | `NONE` | `FINAL` |
 */
object RelayAttachments {

    enum class Kind(val dbValue: String) {
        TEXT("text"),
        IMAGE("image"),
        VIDEO("video"),
        AUDIO("audio"),
        DOCUMENT("document");

        companion object {
            fun fromDb(value: String?): Kind =
                entries.firstOrNull { it.dbValue.equals(value, ignoreCase = true) } ?: TEXT
        }
    }

    enum class Ephemeral(val dbValue: String) {
        NONE("none"),
        VIEW_ONCE("view_once"),
        DISAPPEARING("disappearing");

        companion object {
            fun fromDb(value: String?): Ephemeral =
                entries.firstOrNull { it.dbValue.equals(value, ignoreCase = true) } ?: NONE
        }
    }

    enum class State(val dbValue: String) {
        PLACEHOLDER("placeholder"),
        AVAILABLE("available"),
        OPENED("opened"),
        PURGED("purged"),
        FINAL("final");

        companion object {
            fun fromDb(value: String?): State =
                entries.firstOrNull { it.dbValue.equals(value, ignoreCase = true) } ?: FINAL
        }
    }

    data class Attachment(
        val kind: Kind,
        val ephemeral: Ephemeral,
        val state: State,
    )

    private data class PatternRule(
        val name: String,
        val kind: Kind,
        val regex: Regex,
    )

    private const val OPT_EN_VO_PRE = "(?:view[-\\s]?once\\s+)?"
    private const val OPT_EN_VO_POST = "(?:\\s*(?:\\(\\s*view[-\\s]?once\\s*\\)|view[-\\s]?once))?"
    private const val OPT_FR_VO_PRE = "(?:(?:[aà]\\s+)?vue\\s+unique\\s*[:\\-–—]?\\s*)?"
    private const val OPT_FR_VO_POST =
        "(?:\\s*(?:(?:[aà]\\s+)?vue\\s+unique|\\(\\s*(?:[aà]\\s+)?vue\\s+unique\\s*\\)|[eé]ph[eé]m[eè]re))?"
    private const val OPT_DURATION = "(?:\\s*\\(\\d{1,2}:\\d{2}(?::\\d{2})?\\))?"

    // Ephemeral / prefix detectors (kept in one place alongside the pattern tables).
    private val VIEW_ONCE_GLYPH_PREFIX = Regex("^①\\s*")
    private val VIEW_ONCE_WORDING = Regex(
        "(?:^|[^\\p{L}\\p{N}])(?:view[-\\s]?once|vue\\s+unique|[eé]ph[eé]m[eè]re)(?:$|[^\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )
    private val MEDIA_EMOJI_PREFIX = Regex("^(?:📷|🎥|📹|🎬|🎤|🎙️?|🎵|🔊|📄|📎|💟|🖼️?)\\s*")

    // Full-sentence WhatsApp placeholder patterns (EN + FR).
    private val SENT_PLACEHOLDER_RULES: List<PatternRule> = listOf(
        PatternRule(
            name = "EN_SENT_IMAGE",
            kind = Kind.IMAGE,
            regex = Regex(
                "^sent\\s+(?:a|an)\\s+$OPT_EN_VO_PRE(?:photo|image|picture|sticker|gif)$OPT_EN_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            name = "EN_SENT_VIDEO",
            kind = Kind.VIDEO,
            regex = Regex(
                "^sent\\s+(?:a|an)\\s+${OPT_EN_VO_PRE}video$OPT_EN_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            name = "EN_SENT_AUDIO",
            kind = Kind.AUDIO,
            regex = Regex(
                "^sent\\s+(?:a|an)\\s+$OPT_EN_VO_PRE(?:audio(?:\\s+message)?|voice(?:\\s+(?:message|note))?)$OPT_EN_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            name = "EN_SENT_DOCUMENT",
            kind = Kind.DOCUMENT,
            regex = Regex(
                "^sent\\s+(?:a|an)\\s+${OPT_EN_VO_PRE}document$OPT_EN_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            name = "FR_SENT_IMAGE",
            kind = Kind.IMAGE,
            regex = Regex(
                "^a\\s+envoy[eé]\\s+(?:une\\s+(?:photo|image)|un\\s+(?:autocollant|sticker|gif))$OPT_FR_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            name = "FR_SENT_VIDEO",
            kind = Kind.VIDEO,
            regex = Regex(
                "^a\\s+envoy[eé]\\s+une\\s+vid[eé]o$OPT_FR_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            name = "FR_SENT_AUDIO",
            kind = Kind.AUDIO,
            regex = Regex(
                "^a\\s+envoy[eé]\\s+un\\s+(?:message\\s+(?:audio|vocal)|audio|vocal)$OPT_FR_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            name = "FR_SENT_DOCUMENT",
            kind = Kind.DOCUMENT,
            regex = Regex(
                "^a\\s+envoy[eé]\\s+un\\s+document$OPT_FR_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
    )

    // Short WhatsApp placeholder labels — applied only when guarded by `①`, a media emoji,
    // or explicit view-once wording so plain conversational words like "Photo" stay TEXT.
    private val SHORT_PLACEHOLDER_RULES: List<PatternRule> = listOf(
        PatternRule(
            name = "SHORT_IMAGE",
            kind = Kind.IMAGE,
            regex = Regex(
                "^$OPT_EN_VO_PRE$OPT_FR_VO_PRE(?:photo|image|sticker|autocollant|gif)$OPT_EN_VO_POST$OPT_FR_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            name = "SHORT_VIDEO",
            kind = Kind.VIDEO,
            regex = Regex(
                "^$OPT_EN_VO_PRE${OPT_FR_VO_PRE}vid[eé]o$OPT_EN_VO_POST$OPT_FR_VO_POST$OPT_DURATION\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            name = "SHORT_AUDIO",
            kind = Kind.AUDIO,
            regex = Regex(
                "^$OPT_EN_VO_PRE$OPT_FR_VO_PRE(?:audio(?:\\s+message)?|voice(?:\\s+(?:message|note))?|message\\s+(?:audio|vocal))$OPT_EN_VO_POST$OPT_FR_VO_POST$OPT_DURATION\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            name = "SHORT_DOCUMENT",
            kind = Kind.DOCUMENT,
            regex = Regex(
                "^$OPT_EN_VO_PRE${OPT_FR_VO_PRE}document$OPT_EN_VO_POST$OPT_FR_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
    )

    private val PLAIN_TEXT = Attachment(Kind.TEXT, Ephemeral.NONE, State.FINAL)

    fun classify(
        channel: RelayChannel,
        text: String?,
        hasNotificationImage: Boolean = false,
    ): Attachment {
        if (channel != RelayChannel.WHATSAPP) {
            return if (hasNotificationImage) {
                Attachment(Kind.IMAGE, Ephemeral.NONE, State.AVAILABLE)
            } else {
                PLAIN_TEXT
            }
        }

        val trimmed = text?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return if (hasNotificationImage) {
                Attachment(Kind.IMAGE, Ephemeral.NONE, State.AVAILABLE)
            } else {
                PLAIN_TEXT
            }
        }

        val hasViewOnceGlyph = VIEW_ONCE_GLYPH_PREFIX.containsMatchIn(trimmed)
        val withoutGlyph = if (hasViewOnceGlyph) {
            VIEW_ONCE_GLYPH_PREFIX.replaceFirst(trimmed, "").trimStart()
        } else {
            trimmed
        }

        val hasMediaEmoji = MEDIA_EMOJI_PREFIX.containsMatchIn(withoutGlyph)
        val core = if (hasMediaEmoji) {
            MEDIA_EMOJI_PREFIX.replaceFirst(withoutGlyph, "").trimStart()
        } else {
            withoutGlyph
        }

        val hasViewOnceWording = VIEW_ONCE_WORDING.containsMatchIn(withoutGlyph)
        val ephemeral = if (hasViewOnceGlyph || hasViewOnceWording) {
            Ephemeral.VIEW_ONCE
        } else {
            Ephemeral.NONE
        }

        if (hasNotificationImage) {
            return Attachment(Kind.IMAGE, ephemeral, State.AVAILABLE)
        }

        val matchedSent = SENT_PLACEHOLDER_RULES.firstOrNull { it.regex.matches(core) }
        if (matchedSent != null) {
            return Attachment(matchedSent.kind, ephemeral, State.PLACEHOLDER)
        }

        if (hasViewOnceGlyph || hasMediaEmoji || hasViewOnceWording) {
            val matchedShort = SHORT_PLACEHOLDER_RULES.firstOrNull { it.regex.matches(core) }
            if (matchedShort != null) {
                return Attachment(matchedShort.kind, ephemeral, State.PLACEHOLDER)
            }
        }

        return PLAIN_TEXT
    }
}
