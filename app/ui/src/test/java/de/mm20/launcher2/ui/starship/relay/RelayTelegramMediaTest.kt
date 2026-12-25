package de.mm20.launcher2.ui.starship.relay

import org.junit.Assert.*
import org.junit.Test

class RelayTelegramMediaTest {
    private val ts = 1_800_000_000_000L
    private val post = RelayMessage(
        1, 7, RelayChannel.TELEGRAM, "group", "sender", "🖼 https://example.org", ts,
        false, false, false, kind = RelayAttachments.Kind.IMAGE, state = RelayAttachments.State.AVAILABLE,
        mediaSha256 = "preview", mediaPath = "file", mediaMsgId = "tg_123_456",
    )

    @Test fun delayedPushAndGatewayText() {
        val remote = RelayMessage(1, 7, RelayChannel.TELEGRAM, "group", "sender", "dsl", ts,
            false, false, false, gatewayId = "tg:123:1")
        val push = remote.copy(id = 2, timestamp = ts + 8000, gatewayId = null)
        fun shown(vararg rows: RelayMessage) = telegramThread(rows.toList()) { it.gatewayId }.map { it.id }
        assertEquals(listOf(1L), shown(push, remote))
        assertEquals(listOf(1L, 2L), shown(remote, push.copy(sender = "other")))
        assertEquals(listOf(1L, 2L), shown(remote, push.copy(timestamp = ts + 16000)))
        assertEquals(listOf(1L, 2L), shown(remote, push.copy(gatewayId = "tg:123:2")))
        assertEquals(listOf(1L, 2L), shown(remote, push.copy(notificationTimestamp = ts + 8000)))
    }

    @Test fun onePreviewAndAnIndependentFollowUp() {
        val notification = post.copy(id = 2, body = "https://example.org")
        val followUp = post.copy(id = 3, body = "Separate text", timestamp = ts + 6000)
        val rows = telegramThread(listOf(notification, post, followUp))
        assertEquals(listOf(1L, 3L), rows.map { it.id })
        assertEquals("file", rows.first().mediaPath)
        assertEquals("Separate text", rows.last().body)
        assertEquals(RelayAttachments.Kind.TEXT, rows.last().kind)
        assertNull(rows.last().mediaPath)
        assertFalse(followUp.acceptsTelegramMedia("tg_123_456", ts / 1000))
        assertTrue(post.acceptsTelegramMedia("tg_123_456", ts / 1000))
    }

    @Test fun stickerPreviewAndDistinctSends() {
        val image = post.copy(body = "🖼 Photo")
        val sticker = post.copy(id = 2, body = "🫥  Sticker", mediaMsgId = null)
        assertEquals(listOf(image), telegramThread(listOf(sticker, image)))
        val repeat = image.copy(id = 3, mediaMsgId = "tg_123_457")
        assertEquals(listOf(image, repeat), telegramThread(listOf(image, repeat)))
        val text = post.copy(id = 4, body = "ok", mediaMsgId = null, mediaSha256 = null)
        assertEquals(2, telegramThread(listOf(text, text.copy(id = 5))).size)
    }

    @Test fun notificationDownloadedBeforeSync() {
        val sync = post.copy(id = 3, mediaMsgId = null, mediaSha256 = null, mediaPath = null)
        val rows = telegramThread(listOf(post.copy(body = "Album preview"), sync)) {
            if (it.id == sync.id) "tg:123:456" else null
        }
        assertEquals(listOf(post.copy(id = 3)), rows)
    }

    @Test fun wrongArchiveNeverOverridesAnExplicitMessageId() {
        assertFalse(post.acceptsTelegramMedia("tg_123_456", ts, "tg:123:457"))
        val next = post.copy(id = 2, body = "Different", timestamp = ts)
        val rows = telegramThread(listOf(post, next)) { if (it.id == 1L) "tg:123:456" else "tg:123:457" }
        assertEquals(2, rows.size)
        assertNull(rows.last().mediaPath)
        assertEquals("Different", rows.last().body)
    }
}
