package de.mm20.launcher2.ui.starship.relay

internal data class RelayMember(val name: String, val handle: String, val recipient: String = "") {
    fun matches(query: String) = name.contains(query, true) || handle.contains(query, true)
}

internal data class MentionToken(val start: Int, val end: Int, val query: String) {
    fun complete(text: String, member: RelayMember): Pair<String, Int> {
        val replacement = "@" + member.handle + if (end == text.length) " " else ""
        return text.replaceRange(start, end, replacement) to (start + replacement.length)
    }
}

private fun Char.isMentionChar() = isLetterOrDigit() || this == '_'

internal fun mentionToken(text: String, cursor: Int): MentionToken? {
    var start = cursor
    while (start > 0 && text[start - 1].isMentionChar()) start--
    if (start == 0 || text[start - 1] != '@') return null
    if (start > 1 && !text[start - 2].isWhitespace() && text[start - 2] !in "([{") return null
    var end = cursor
    while (end < text.length && text[end].isMentionChar()) end++
    return MentionToken(start - 1, end, text.substring(start, cursor))
}

// Compose positions count UTF-16 units. The gateway expects Unicode scalar offsets
// in the trimmed message, then converts to the provider's wire format.
data class RelayTag(val start: Int, val handle: String, val recipient: String)

internal fun moveMentions(tags: List<RelayTag>, old: String, new: String): List<RelayTag> {
    if (tags.isEmpty() || old == new) return tags
    val left = old.commonPrefixWith(new).length
    val right = old.commonSuffixWith(new).length.coerceAtMost(minOf(old.length, new.length) - left)
    return tags.mapNotNull { tag ->
        val start = when {
            tag.start + tag.handle.length + 1 <= left -> tag.start
            tag.start >= old.length - right -> tag.start + new.length - old.length
            else -> return@mapNotNull null
        }
        val end = start + tag.handle.length + 1
        if (!new.startsWith("@"+tag.handle, start) ||
            (start > 0 && !new[start - 1].isWhitespace() && new[start - 1] !in "([{") ||
            new.getOrNull(end)?.isMentionChar() == true
        ) null else tag.copy(start = start)
    }
}

internal fun wireMentions(text: String, tags: List<RelayTag>): List<RelayTag> {
    val leading = text.length - text.trimStart().length
    return tags.filter { it.start >= leading && text.startsWith("@"+it.handle, it.start) }
        .map { it.copy(start = text.codePointCount(leading, it.start)) }
}
