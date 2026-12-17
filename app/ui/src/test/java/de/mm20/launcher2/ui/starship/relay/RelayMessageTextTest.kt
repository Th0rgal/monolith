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
