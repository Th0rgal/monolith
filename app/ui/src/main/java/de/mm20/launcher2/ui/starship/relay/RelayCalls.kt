package de.mm20.launcher2.ui.starship.relay

/** Only invoked for provider call notifications. Never interpret ordinary message text as a call. */
internal object RelayCalls {
    private val missed = Regex("""(?i)(?<!\p{L})(missed|manqu[ée]e?s?|perdida|não atendida)(?!\p{L})""")
    private val incoming = Regex("""(?i)(?<!\p{L})(incoming|calling you|entrant[e]?|recebida|a ligar)(?!\p{L})""")
    private val video = Regex("""(?i)v[ií]d[eé]o""")
    private val voice = Regex("""(?i)(?<!\p{L})(voice|audio|vocal|voz)(?!\p{L})""")

    fun label(text: String, isMissed: Boolean, isIncoming: Boolean, isVideo: Boolean): String? {
        val status = when {
            isMissed || missed.containsMatchIn(text) -> "Missed"
            isIncoming || incoming.containsMatchIn(text) -> "Incoming"
            else -> return null // Outgoing, ongoing or ambiguous
        }
        val kind = when {
            isVideo || video.containsMatchIn(text) -> "video call"
            isIncoming || voice.containsMatchIn(text) -> "voice call"
            else -> "call"
        }
        return "$status $kind"
    }
}
