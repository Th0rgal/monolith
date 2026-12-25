package de.mm20.launcher2.ui.starship.relay

import org.junit.Assert.assertEquals
import org.junit.Test

class RelayMessageTextTest {
    @Test fun conversationMonograms() {
        assertEquals("LZ" to 0xFF08746E.toInt(), notificationMonogram("LFG Labs <> ZkNox"))
        assertEquals("RE", notificationMonogram("📷 Relay").first)
        assertEquals("ÉM", notificationMonogram("Éva Martin").first)
        assertEquals("?", notificationMonogram("✨").first)
    }

    @Test fun missedViewOnce() {
        val body = "① View-once media · Preview unavailable"
        val attachment = RelayAttachments.classify(RelayChannel.WHATSAPP, body)
        assertEquals(RelayAttachments.Ephemeral.VIEW_ONCE, attachment.ephemeral)
        assertEquals(RelayAttachments.State.PLACEHOLDER, attachment.state)
        assertEquals("View-once media", photoPreview(body))
        assertEquals("", cleanMediaCaption(body))
    }

    @Test fun privatePreviewMatchesOnlyItsOwnReceipt() {
        val row = RelayMessage(1, 1, RelayChannel.WHATSAPP, "chat", "sender",
            RelayAttachments.MISSED_VIEW_ONCE, 1000, false, false, false,
            ephemeral = RelayAttachments.Ephemeral.VIEW_ONCE, gatewayId = "first")
        val reserved = setOf("first", "second")
        assertEquals(true, RelayMediaClient.canAttachArchive(row, "first", reserved))
        assertEquals(false, RelayMediaClient.canAttachArchive(row, "second", reserved))
        assertEquals(false, RelayMediaClient.canAttachArchive(row.copy(gatewayId = null), "first", reserved))
        val neighbor = row.copy(body = "caption", ephemeral = RelayAttachments.Ephemeral.NONE)
        assertEquals(false, RelayMediaClient.canAttachArchive(neighbor, "first", reserved))
        assertEquals(true, RelayMediaClient.canAttachArchive(neighbor, "other", reserved))
    }

    @Test fun liveVoiceLevels() {
        assertEquals(0f, voiceLevel(100))
        assertEquals(.5f, voiceLevel(4100))
        assertEquals(1f, voiceLevel(32767))
    }

    @Test fun photoCaption() {
        val url = "https://x.com/name/status/123?s=52&t=" + "a".repeat(160)
        for (marker in listOf("🖼", "🖼️", "📷", "① 🖼️", "[Photo]")) {
            assertEquals("", cleanMediaCaption(marker))
            val caption = cleanMediaCaption("$marker\n$url")
            assertEquals(url, caption)
            assertEquals(MessageLink(0, url.length, url), messageLinks(caption).single())
        }
        assertEquals("Look 🖼️", cleanMediaCaption("Look 🖼️"))
    }

    @Test fun individualTargets() {
        val text = "🙂 (https://example.org/a(b)), then x.com/status/2."
        val links = messageLinks(text).toList()
        assertEquals(0, messageLinks("box.com/status/2").count())
        assertEquals(listOf("https://example.org/a(b)", "https://x.com/status/2"), links.map { it.url })
        assertEquals(listOf("https://example.org/a(b)", "x.com/status/2"), links.map { text.substring(it.start, it.end) })
    }
}
