package de.mm20.launcher2.ui.starship.relay

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class RelayVideoSourceTest {
    private val video = RelayMessage(1, 2, RelayChannel.WHATSAPP, "chat", "sender",
        "[Video]", 1000, false, false, false, kind = RelayAttachments.Kind.VIDEO,
        gatewayId = "video1", state = RelayAttachments.State.PLACEHOLDER)

    @Test fun exactIdentityAndPurge() {
        assertTrue(RelayArchiveRetry.eligible(video))
        assertFalse(RelayArchiveRetry.eligible(video.copy(mediaMsgId = "video2")))
        assertFalse(RelayArchiveRetry.eligible(video.copy(state = RelayAttachments.State.PURGED)))
        assertFalse(RelayMediaClient.canAttachArchive(video, "video2", emptySet()))
        val once = video.copy(ephemeral = RelayAttachments.Ephemeral.VIEW_ONCE)
        assertFalse(RelayMediaClient.canAttachArchive(once.copy(gatewayId = null), "video1", emptySet()))
        assertFalse(RelayArchiveRetry.eligible(once.copy(state = RelayAttachments.State.AVAILABLE)))
        assertTrue(RelayArchiveRetry.eligible(once))
    }

    @Test fun distinguishPostersAndRejectPartialFiles() {
        val dir = Files.createTempDirectory("relay-video").toFile()
        try {
            val jpg = byteArrayOf(-1, -40, -1, -32)
            val mp4 = byteArrayOf(0, 0, 0, 24) + "ftyp".toByteArray()
            fun save(bytes: ByteArray, expected: Long = bytes.size.toLong()) =
                RelayMediaClient.writeAndVerifyAtomic(bytes.inputStream(), dir, null, expected)?.second
            assertNull(save(mp4, 20))
            assertNull(save(mp4, 3))
            assertEquals(0, dir.listFiles()!!.size)
            assertTrue(save(jpg)!!.isVideoPoster())
            assertFalse(save(mp4)!!.isVideoPoster())
        } finally { dir.deleteRecursively() }
    }
}
