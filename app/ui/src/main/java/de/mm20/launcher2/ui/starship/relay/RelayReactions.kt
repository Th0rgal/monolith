package de.mm20.launcher2.ui.starship.relay

/**
 * Pure-Kotlin reaction parsing and thread attachment logic for Telegram, WhatsApp, and Signal.
 * Matches standalone reaction notification messages (EN & FR) onto their target message bubble
 * so they render as floating bottom-right reaction chips instead of separate chat rows.
 */
internal object RelayReactions {

    private val TG_REACTION_REGEX = Regex(
        "^(\\S+)\\s+to\\s+(?:your\\s+)?[\"“«](.+)[\"”»]\\.?$",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val WA_REACTION_EN_REGEX = Regex(
        "^Reacted\\s+(\\S+)\\s+to(?:\\s+your\\s+message)?:?\\s*[\"“«](.+)[\"”»]\\.?$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val WA_REACTION_FR_REGEX = Regex(
        "^A\\s+r[eé]agi\\s+(?:par\\s+)?(\\S+)\\s+[aà](?:\\s+votre\\s+message)?:?\\s*[\"“«](.+)[\"”»]\\.?$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val PHOTO_REACTION_REGEX = Regex(
        "^(?:Reacted\\s+|A\\s+r[eé]agi\\s+(?:par\\s+)?)?(\\S+)\\s+(?:to|[aà])\\s+(?:your\\s+|a\\s+|an\\s+|une\\s+|un\\s+|votre\\s+)?(?:photo|image|video|vid[eé]o|message|voice\\s+message|audio|sticker|document)\\.?$",
        RegexOption.IGNORE_CASE,
    )
    private val LEADING_PREFIX_EMOJI = Regex("^(?:🔗|📷|🖼️?|🎥|📹|🎬|🎤|🎙️?|🎵|📄|💟|①)\\s*")

    data class ParsedReaction(
        val emoji: String,
        val snippet: String,
        val targetsOutgoing: Boolean,
        val targetsMedia: Boolean = false,
    )

    data class ProcessedThread(
        val displayMessages: List<RelayMessage>,
        val reactionsByMessageId: Map<Long, List<Pair<String, Int>>>,
        val myReactionsByMessageId: Map<Long, Set<String>> = emptyMap(),
    )

    fun parseReaction(raw: String): ParsedReaction? {
        val trimmed = sanitizeDisplayName(raw)
        if (trimmed.isEmpty()) return null

        TG_REACTION_REGEX.matchEntire(trimmed)?.let { m ->
            return ParsedReaction(
                emoji = m.groupValues[1].trim(),
                snippet = m.groupValues[2].trim(),
                targetsOutgoing = trimmed.contains(" to your ", ignoreCase = true),
            )
        }
        WA_REACTION_EN_REGEX.matchEntire(trimmed)?.let { m ->
            return ParsedReaction(
                emoji = m.groupValues[1].trim(),
                snippet = m.groupValues[2].trim(),
                targetsOutgoing = false,
            )
        }
        WA_REACTION_FR_REGEX.matchEntire(trimmed)?.let { m ->
            return ParsedReaction(
                emoji = m.groupValues[1].trim(),
                snippet = m.groupValues[2].trim(),
                targetsOutgoing = false,
            )
        }
        PHOTO_REACTION_REGEX.matchEntire(trimmed)?.let { m ->
            return ParsedReaction(
                emoji = m.groupValues[1].trim(),
                snippet = "",
                targetsOutgoing = trimmed.contains(" your ", ignoreCase = true) ||
                    trimmed.contains(" votre ", ignoreCase = true),
                targetsMedia = true,
            )
        }
        return null
    }

    fun processThreadReactions(
        messages: List<RelayMessage>,
        dbReactions: Map<Long, List<RelayReactionEntry>> = emptyMap(),
    ): ProcessedThread {
        val hiddenIds = HashSet<Long>()
        val rawReactions = LinkedHashMap<Long, MutableList<Pair<String, String>>>()
        val myReactions = HashMap<Long, MutableSet<String>>()

        // Seed with structured reactions persisted from Signal bridge / local optimistic taps
        for ((targetId, entries) in dbReactions) {
            val list = rawReactions.getOrPut(targetId) { mutableListOf() }
            for (e in entries) {
                val senderKey = sanitizeDisplayName(e.sender).lowercase()
                if (list.none { it.first == senderKey && it.second == e.emoji }) {
                    list.add(senderKey to e.emoji)
                }
                if (e.isOutgoing) {
                    myReactions.getOrPut(targetId) { LinkedHashSet() }.add(e.emoji)
                }
            }
        }

        for ((idx, m) in messages.withIndex()) {
            // Hide any legacy Signal "null" placeholder message that predated DB v7 cleanup
            if (m.channel == RelayChannel.SIGNAL &&
                m.kind == RelayAttachments.Kind.TEXT &&
                m.body.trim().let { it.equals("null", ignoreCase = true) || it.equals("none", ignoreCase = true) }
            ) {
                hiddenIds.add(m.id)
                continue
            }
            if (m.isOutgoing || m.kind != RelayAttachments.Kind.TEXT) continue
            val parsed = parseReaction(m.body) ?: continue

            val target = findReactionTarget(messages, idx, parsed)
            if (target != null) {
                hiddenIds.add(m.id)
                val list = rawReactions.getOrPut(target.id) { mutableListOf() }
                val senderKey = sanitizeDisplayName(m.sender).lowercase()
                if (list.none { it.first == senderKey && it.second == parsed.emoji }) {
                    list.add(senderKey to parsed.emoji)
                }
            }
        }

        val grouped = HashMap<Long, List<Pair<String, Int>>>(rawReactions.size)
        for ((targetId, pairs) in rawReactions) {
            val counts = LinkedHashMap<String, Int>()
            for ((_, emoji) in pairs) {
                counts[emoji] = (counts[emoji] ?: 0) + 1
            }
            grouped[targetId] = counts.entries.map { it.key to it.value }
        }

        val display = if (hiddenIds.isEmpty()) messages else messages.filter { it.id !in hiddenIds }
        return ProcessedThread(
            displayMessages = display,
            reactionsByMessageId = grouped,
            myReactionsByMessageId = myReactions,
        )
    }

    internal fun normalizeForMatch(raw: String): String {
        var s = sanitizeDisplayName(raw)
        s = LEADING_PREFIX_EMOJI.replaceFirst(s, "").trim()
        s = s.removeSuffix("…").removeSuffix("...").trim()
        // WhatsApp link notification previews prepend "Title | Message text"
        return s.lowercase()
    }

    private fun findReactionTarget(
        messages: List<RelayMessage>,
        reactionIdx: Int,
        reaction: ParsedReaction,
    ): RelayMessage? {
        val normSnippet = normalizeForMatch(reaction.snippet)
        val snippetAfterPipe = normSnippet.substringAfter(" | ", "").trim()
        var bestFallback: RelayMessage? = null

        for (i in (reactionIdx - 1) downTo 0) {
            val cand = messages[i]
            if (parseReaction(cand.body) != null) continue
            if (reaction.targetsOutgoing && !cand.isOutgoing) continue

            if (reaction.targetsMedia) {
                if (cand.kind != RelayAttachments.Kind.TEXT || !cand.mediaPath.isNullOrBlank()) {
                    return cand
                }
                continue
            }

            val candNorm = normalizeForMatch(cand.body)
            if (candNorm.isEmpty() || normSnippet.isEmpty()) continue

            if (candNorm == normSnippet) return cand
            if (snippetAfterPipe.length >= 6 && (candNorm == snippetAfterPipe || candNorm.contains(snippetAfterPipe))) {
                return cand
            }
            val candAfterPipe = candNorm.substringAfter(" | ", "").trim()
            if (candAfterPipe.length >= 6 && (candAfterPipe == normSnippet || normSnippet.contains(candAfterPipe))) {
                return cand
            }

            val prefixLen = minOf(20, normSnippet.length, candNorm.length)
            if (prefixLen >= 6 && (
                    candNorm.contains(normSnippet) ||
                        normSnippet.contains(candNorm) ||
                        candNorm.startsWith(normSnippet.take(prefixLen))
                    )
            ) {
                if (bestFallback == null) bestFallback = cand
            }
        }
        return bestFallback
    }
}
