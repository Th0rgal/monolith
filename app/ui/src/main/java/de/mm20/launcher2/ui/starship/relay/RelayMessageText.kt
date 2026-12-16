package de.mm20.launcher2.ui.starship.relay

private val URL_REGEX = Regex(
    "(?<![A-Za-z0-9_@.])(?:https?://|(?:www\\.|(?:mobile\\.)?(?:x|twitter)\\.com/))[^\\s<>\"']+",
    RegexOption.IGNORE_CASE,
)
private val mediaPrefix = Regex("^(?:🖼|📷|🎥|📹|🎬|🎤|🎙|🎵|📄|📎|💟)\uFE0F?")

internal data class MessageLink(val start: Int, val end: Int, val url: String)

internal fun messageLinks(text: String): Sequence<MessageLink> = URL_REGEX.findAll(text).mapNotNull { match ->
    val unmatched = (match.value.count { it == ')' } - match.value.count { it == '(' }).coerceAtLeast(0)
    var label = match.value.trimEnd('.', ',', ';', ':', '!', '?', ']', '}')
    label = label.dropLast(minOf(unmatched, label.takeLastWhile { it == ')' }.length))
    val url = when {
        label.startsWith("http://", true) || label.startsWith("https://", true) ->
            label.substringBefore("://").lowercase() + "://" + label.substringAfter("://")
        else -> "https://$label"
    }
    if (url.substringAfter("://").substringBefore('/').isBlank()) return@mapNotNull null
    MessageLink(match.range.first, match.range.first + label.length, url)
}

internal fun cleanMediaCaption(raw: String): String {
    var trimmed = raw.trim().removePrefix("①").trimStart()
        .replaceFirst(mediaPrefix, "").trimStart()
    for (tag in listOf("[Image]", "[Photo]", "[Video]", "[Audio]", "[Voice]", "[Document]", "[Sticker]")) {
        if (trimmed.startsWith(tag, ignoreCase = true)) {
            trimmed = trimmed.substring(tag.length).trim()
        }
    }
    return if (trimmed.equals("photo", ignoreCase = true) ||
        trimmed.equals("image", ignoreCase = true) ||
        trimmed.equals("video", ignoreCase = true) ||
        trimmed.equals("audio", ignoreCase = true) ||
        trimmed.equals("voice message", ignoreCase = true) ||
        trimmed.equals("sticker", ignoreCase = true) ||
        trimmed.equals("document", ignoreCase = true) ||
        trimmed.equals("sent a photo", ignoreCase = true) ||
        trimmed.equals("sent a video", ignoreCase = true) ||
        trimmed.equals("sent a voice message", ignoreCase = true)
    ) {
        ""
    } else {
        trimmed
    }
}
