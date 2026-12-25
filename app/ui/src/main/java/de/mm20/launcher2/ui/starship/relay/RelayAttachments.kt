package de.mm20.launcher2.ui.starship.relay

/**
 * Classifies incoming and outgoing notification text into structured attachment metadata
 * (`kind`, `ephemeral`, `state`).
 *
 * Recognizes EN/FR WhatsApp media placeholder phrases, view-once markers (`①` and wording),
 * Telegram/Signal photo prefixes (`🖼`, `📷`), and attached notification images.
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
        QUEUED("queued"),
        SENDING("sending"),
        FAILED("failed"),
        UNCONFIRMED("unconfirmed"),
        FINAL("final");

        val isLocalSend get() = this == QUEUED || this == SENDING || this == FAILED || this == UNCONFIRMED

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
        val kind: Kind,
        val regex: Regex,
    )

    private const val OPT_EN_VO_PRE = "(?:view[-\\s]?once\\s+)?"
    private const val OPT_EN_VO_POST = "(?:\\s*(?:\\(\\s*view[-\\s]?once\\s*\\)|view[-\\s]?once))?"
    private const val OPT_FR_VO_PRE = "(?:(?:[aà]\\s+)?vue\\s+unique\\s*[:\\-–—]?\\s*)?"
    private const val OPT_FR_VO_POST =
        "(?:\\s*(?:(?:[aà]\\s+)?vue\\s+unique|\\(\\s*(?:[aà]\\s+)?vue\\s+unique\\s*\\)|[eé]ph[eé]m[eè]re))?"
    private const val OPT_DURATION = "(?:\\s*\\(\\d{1,2}:\\d{2}(?::\\d{2})?\\))?"

    // Ephemeral / prefix detectors
    private val VIEW_ONCE_GLYPH_PREFIX = Regex("^①\\s*")
    private val VIEW_ONCE_WORDING = Regex(
        "(?:^|[^\\p{L}\\p{N}])(?:view[-\\s]?once|vue\\s+unique|[eé]ph[eé]m[eè]re|self[-\\s]?destructing|expiring)(?:$|[^\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )
    private val MEDIA_EMOJI_PREFIX = Regex("^(?:📷|🎥|📹|🎬|🎤|🎙️?|🎵|🔊|📄|📎|💟|🖼️?)\\s*")
    private val PHOTO_EMOJI_PREFIX = Regex("^(?:📷|🖼️?|💟)\\s*")
    private val VIDEO_EMOJI_PREFIX = Regex("^(?:🎥|📹|🎬)\\s*")
    private val AUDIO_EMOJI_PREFIX = Regex("^(?:🎤|🎙️?|🎵|🔊)\\s*")
    private val DOC_EMOJI_PREFIX = Regex("^(?:📄|📎)\\s*")
    private val BRACKET_TAG_REGEX = Regex("^\\[(Image|Photo|Video|Audio|Voice|Document|Sticker)\\](?:\\s+.*)?$", RegexOption.IGNORE_CASE)

    // Full-sentence media placeholder patterns (EN + FR)
    private val SENT_PLACEHOLDER_RULES: List<PatternRule> = listOf(
        PatternRule(
            kind = Kind.IMAGE,
            regex = Regex(
                "^sent\\s+(?:a|an)\\s+$OPT_EN_VO_PRE(?:photo|image|picture|sticker|gif)$OPT_EN_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            kind = Kind.VIDEO,
            regex = Regex(
                "^sent\\s+(?:a|an)\\s+${OPT_EN_VO_PRE}video$OPT_EN_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            kind = Kind.AUDIO,
            regex = Regex(
                "^sent\\s+(?:a|an)\\s+$OPT_EN_VO_PRE(?:audio(?:\\s+message)?|voice(?:\\s+(?:message|note))?)$OPT_EN_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            kind = Kind.DOCUMENT,
            regex = Regex(
                "^sent\\s+(?:a|an)\\s+${OPT_EN_VO_PRE}document$OPT_EN_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            kind = Kind.IMAGE,
            regex = Regex(
                "^a\\s+envoy[eé]\\s+(?:une\\s+(?:photo|image)|un\\s+(?:autocollant|sticker|gif))$OPT_FR_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            kind = Kind.VIDEO,
            regex = Regex(
                "^a\\s+envoy[eé]\\s+une\\s+vid[eé]o$OPT_FR_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            kind = Kind.AUDIO,
            regex = Regex(
                "^a\\s+envoy[eé]\\s+un\\s+(?:message\\s+(?:audio|vocal)|audio|vocal)$OPT_FR_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            kind = Kind.DOCUMENT,
            regex = Regex(
                "^a\\s+envoy[eé]\\s+un\\s+document$OPT_FR_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
    )

    // Short placeholder labels (require a view-once marker or media emoji so plain words stay TEXT)
    private val SHORT_PLACEHOLDER_RULES: List<PatternRule> = listOf(
        PatternRule(
            kind = Kind.IMAGE,
            regex = Regex(
                "^$OPT_EN_VO_PRE$OPT_FR_VO_PRE(?:photo|image|sticker|autocollant|gif)$OPT_EN_VO_POST$OPT_FR_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            kind = Kind.VIDEO,
            regex = Regex(
                "^$OPT_EN_VO_PRE${OPT_FR_VO_PRE}vid[eé]o$OPT_EN_VO_POST$OPT_FR_VO_POST$OPT_DURATION\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            kind = Kind.AUDIO,
            regex = Regex(
                "^$OPT_EN_VO_PRE$OPT_FR_VO_PRE(?:audio(?:\\s+message)?|voice(?:\\s+(?:message|note))?|message\\s+(?:audio|vocal))$OPT_EN_VO_POST$OPT_FR_VO_POST$OPT_DURATION\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
        PatternRule(
            kind = Kind.DOCUMENT,
            regex = Regex(
                "^$OPT_EN_VO_PRE${OPT_FR_VO_PRE}document$OPT_EN_VO_POST$OPT_FR_VO_POST\\.?$",
                RegexOption.IGNORE_CASE,
            ),
        ),
    )

    private val PLAIN_TEXT = Attachment(Kind.TEXT, Ephemeral.NONE, State.FINAL)

    const val MISSED_VIEW_ONCE = "① View-once media · Preview unavailable"

    fun classify(
        channel: RelayChannel,
        text: String?,
        hasNotificationImage: Boolean = false,
    ): Attachment {
        val trimmed = text?.trim().orEmpty()

        val hasViewOnceGlyph = VIEW_ONCE_GLYPH_PREFIX.containsMatchIn(trimmed)
        val withoutGlyph = if (hasViewOnceGlyph) {
            VIEW_ONCE_GLYPH_PREFIX.replaceFirst(trimmed, "").trimStart()
        } else {
            trimmed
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
        if (trimmed.isEmpty()) return PLAIN_TEXT

        // Telegram & Signal prefix media notifications/captions with emoji or ① (view-once/TTL)
        if (channel == RelayChannel.TELEGRAM || channel == RelayChannel.SIGNAL) {
            if (hasViewOnceGlyph || PHOTO_EMOJI_PREFIX.containsMatchIn(withoutGlyph)) {
                return Attachment(Kind.IMAGE, ephemeral, State.PLACEHOLDER)
            }
            if (VIDEO_EMOJI_PREFIX.containsMatchIn(withoutGlyph)) {
                return Attachment(Kind.VIDEO, ephemeral, State.PLACEHOLDER)
            }
            if (AUDIO_EMOJI_PREFIX.containsMatchIn(withoutGlyph)) {
                return Attachment(Kind.AUDIO, ephemeral, State.PLACEHOLDER)
            }
            if (DOC_EMOJI_PREFIX.containsMatchIn(withoutGlyph)) {
                return Attachment(Kind.DOCUMENT, ephemeral, State.PLACEHOLDER)
            }
            if (hasViewOnceWording && (withoutGlyph.contains("photo", ignoreCase = true) || withoutGlyph.contains("image", ignoreCase = true))) {
                return Attachment(Kind.IMAGE, Ephemeral.VIEW_ONCE, State.PLACEHOLDER)
            }
            val matchedSent = SENT_PLACEHOLDER_RULES.firstOrNull { it.regex.matches(withoutGlyph) }
            if (matchedSent != null) {
                return Attachment(matchedSent.kind, ephemeral, State.PLACEHOLDER)
            }
            return PLAIN_TEXT
        }

        if (channel != RelayChannel.WHATSAPP) {
            return PLAIN_TEXT
        }

        if (trimmed == MISSED_VIEW_ONCE) {
            return Attachment(Kind.IMAGE, Ephemeral.VIEW_ONCE, State.PLACEHOLDER)
        }

        // Handle bracket tags synced from wa-memory ([Image], [Video], [Document], etc.)
        BRACKET_TAG_REGEX.matchEntire(withoutGlyph)?.let { m ->
            val kind = when (m.groupValues[1].lowercase()) {
                "image", "photo", "sticker" -> Kind.IMAGE
                "video" -> Kind.VIDEO
                "audio", "voice" -> Kind.AUDIO
                else -> Kind.DOCUMENT
            }
            return Attachment(kind, ephemeral, State.PLACEHOLDER)
        }

        val hasMediaEmoji = MEDIA_EMOJI_PREFIX.containsMatchIn(withoutGlyph)
        val core = if (hasMediaEmoji) {
            MEDIA_EMOJI_PREFIX.replaceFirst(withoutGlyph, "").trimStart()
        } else {
            withoutGlyph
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
            // Captioned WA emoji prefixes (e.g. "📷 Lunch today", "🎥 Demo", "🎤 Voice message")
            if (hasMediaEmoji) {
                val emojiKind = when {
                    PHOTO_EMOJI_PREFIX.containsMatchIn(withoutGlyph) -> Kind.IMAGE
                    VIDEO_EMOJI_PREFIX.containsMatchIn(withoutGlyph) -> Kind.VIDEO
                    AUDIO_EMOJI_PREFIX.containsMatchIn(withoutGlyph) -> Kind.AUDIO
                    DOC_EMOJI_PREFIX.containsMatchIn(withoutGlyph) -> Kind.DOCUMENT
                    else -> null
                }
                if (emojiKind != null) {
                    return Attachment(emojiKind, ephemeral, State.PLACEHOLDER)
                }
            }
        }

        return PLAIN_TEXT
    }
}
