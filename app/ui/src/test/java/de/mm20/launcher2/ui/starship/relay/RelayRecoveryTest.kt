package de.mm20.launcher2.ui.starship.relay

import org.junit.Assert.*
import org.junit.Test

class RelayRecoveryTest {
    @Test
    fun malformedPagesNeverCompleteRecovery() {
        assertNull(RelayTextSync.parsePage("{\"error\":\"offline\"}"))
        assertNull(RelayTextSync.parsePage("["))
        assertEquals(0, RelayTextSync.parsePage("[]")?.size)
    }

    private fun incoming(id: Int) = RelayTextSync.RemoteMessage(
        msgId = "row-$id", chatJid = "test@lid", sender = "Contact", text = "Yes",
        tsUnix = 1_800_000_000L + id / 3, fromMe = false,
    )

    @Test
    fun recoveryTraversesBusyDaysAndReplaysBoundarySeconds() {
        val history = (0..1249).map(::incoming)
        val seen = mutableSetOf<String>()
        val cursors = mutableListOf<Long>()
        assertTrue(RelayTextSync.drainPages(0, { since ->
            cursors.add(since)
            history.filter { it.tsUnix > since }.take(500)
        }) { page -> seen.addAll(page.map { it.msgId }) })
        assertEquals(1250, seen.size)
        assertEquals(3, cursors.size)
        assertEquals(history[499].tsUnix - 1, cursors[1])
    }

    @Test
    fun incompleteRecoveryDoesNotReportSuccessOrSpin() {
        var requests = 0
        assertFalse(RelayTextSync.drainPages(0, {
            requests++
            List(500) { incoming(it).copy(tsUnix = 20) }
        }) {})
        assertEquals(2, requests)
        assertFalse(RelayTextSync.drainPages(0, { null }) {})
    }
}
