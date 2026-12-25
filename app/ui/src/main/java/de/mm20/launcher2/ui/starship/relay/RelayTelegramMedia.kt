package de.mm20.launcher2.ui.starship.relay

private val telegramKey = Regex("tg:-?[0-9]+:[0-9]+")

internal fun telegramArchiveId(gatewayId: String?): String? =
    gatewayId?.takeIf(telegramKey::matches)?.replace(':', '_')

// Telegram notifications and the archive use the provider's second. A nearby
// chat message is not evidence that the sender attached the previous photo.
internal fun RelayMessage.acceptsTelegramMedia(
    archiveId: String,
    archiveTime: Long,
    gatewayId: String? = null,
): Boolean {
    if (channel != RelayChannel.TELEGRAM) return !archiveId.startsWith("tg_")
    if (!archiveId.startsWith("tg_")) return false
    val exact = telegramArchiveId(gatewayId)
    return if (exact != null) exact == archiveId
    else timestamp / 1000 == normalizeToEpochMs(archiveTime) / 1000
}

private fun RelayMessage.withoutArchive() = copy(
    kind = RelayAttachments.Kind.TEXT, state = RelayAttachments.State.FINAL,
    mediaPath = null, mediaSha256 = null, mediaMsgId = null,
)

private fun RelayMessage.caption() = cleanMediaCaption(body.trim().removePrefix("🫥").trimStart())

internal const val TELEGRAM_PUSH_DELAY_MS = 15_000L

// Repair the thread projection without deleting notification history or changing read receipts.
internal fun telegramThread(
    rows: List<RelayMessage>,
    gatewayId: (RelayMessage) -> String? = { null },
): List<RelayMessage> {
    val incoming = rows.filter {
        it.channel == RelayChannel.TELEGRAM && !it.isOutgoing &&
            it.ephemeral == RelayAttachments.Ephemeral.NONE
    }
    val hidden = mutableSetOf<Long>()
    // Pre-v12 duplicates remain in storage. Hide only a unique push/gateway
    // pair in the shared thread and notification view, preserving real repeats.
    val legacy = incoming.filter {
        it.notificationTimestamp == null && it.kind == RelayAttachments.Kind.TEXT &&
            it.mediaPath.isNullOrBlank() && it.editedAt == null
    }
    for (push in legacy.filter { gatewayId(it).isNullOrBlank() }) {
        fun matches(remote: RelayMessage, local: RelayMessage) =
            remote.contactId == local.contactId && remote.sender == local.sender &&
                remote.body == local.body && local.timestamp - remote.timestamp in 0L..TELEGRAM_PUSH_DELAY_MS
        val remote = legacy.singleOrNull { !gatewayId(it).isNullOrBlank() && matches(it, push) } ?: continue
        if (legacy.count { gatewayId(it).isNullOrBlank() && matches(remote, it) } == 1) hidden.add(push.id)
    }
    val detached = mutableSetOf<Long>()
    val owners = mutableListOf<RelayMessage>()
    val replacements = mutableMapOf<Long, RelayMessage>()
    val byKey = incoming.mapNotNull { row ->
        telegramArchiveId(gatewayId(row))?.let { it to row }
    }.toMap()
    val archived = incoming.filter { it.mediaMsgId?.startsWith("tg_") == true }
    for ((archive, copies) in archived.groupBy { it.mediaMsgId }) {
        val (candidates, mismatched) = copies.partition {
            val exact = telegramArchiveId(gatewayId(it))
            exact == null || exact == archive
        }
        mismatched.forEach { detached.add(it.id) }
        val preview = candidates.minWithOrNull(
            compareByDescending<RelayMessage> { it.body.startsWith("🖼") }
                .thenBy { it.timestamp }.thenBy { it.id }
        ) ?: continue
        // The notification may have downloaded the preview before sync supplied
        // the canonical caption. Show that preview on the canonical row.
        val canonical = byKey[archive]
        val owner = if (canonical != null && canonical.mediaMsgId.isNullOrBlank()) {
            canonical.copy(
                kind = preview.kind, state = preview.state, mediaPath = preview.mediaPath,
                mediaSha256 = preview.mediaSha256, mediaMsgId = archive,
            ).also { replacements[it.id] = it }
        } else canonical ?: preview
        owners.add(owner)
        for (row in candidates) {
            if (row.id == owner.id) continue
            if (row.timestamp / 1000 == owner.timestamp / 1000 && row.sender == owner.sender &&
                (row.caption() == owner.caption() || row.caption().isBlank() || canonical != null)
            ) hidden.add(row.id) else detached.add(row.id)
        }
    }
    // A notification can already have a preview but no archive ID. Pair it
    // only with an unambiguous copy in the same conversation and second.
    for (row in incoming) {
        if (!row.mediaMsgId.isNullOrBlank() || !gatewayId(row).isNullOrBlank()) continue
        val owner = owners.singleOrNull {
            it.contactId == row.contactId && it.sender == row.sender &&
                it.timestamp / 1000 == row.timestamp / 1000 &&
                (row.mediaSha256.isNullOrBlank() || row.mediaSha256 == it.mediaSha256) &&
                (row.caption() == it.caption() || (row.caption().isBlank() && !row.mediaSha256.isNullOrBlank()))
        } ?: continue
        if (row.body != owner.body || !row.mediaSha256.isNullOrBlank()) hidden.add(row.id)
    }
    return rows.mapNotNull {
        when (it.id) {
            in hidden -> null
            in detached -> it.withoutArchive()
            else -> replacements[it.id] ?: it
        }
    }
}
