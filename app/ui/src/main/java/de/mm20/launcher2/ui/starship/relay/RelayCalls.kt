package de.mm20.launcher2.ui.starship.relay

/** Only invoked for provider call notifications. Never interpret ordinary message text as a call. */
internal object RelayCalls {
    private val missed = Regex("""(?i)\b(missed|manqu[ée]e?|perdida|não atendida)\b""")
    private val incoming = Regex("""(?i)\b(incoming|calling you|entrant[e]?|recebida|a ligar)\b""")
    private val video = Regex("""(?i)v[ií]d[eé]o""")
    private val voice = Regex("""(?i)\b(voice|audio|vocal|voz)\b""")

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
