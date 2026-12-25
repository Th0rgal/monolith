package de.mm20.launcher2.ui.starship.relay

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RelayReadSyncTest {
    @Test
    fun onlyAcknowledgeSuccessfulBatchesAndRequestedMessages() {
        val rows = listOf("seen" to true) + (1..500).map { "tg:1:$it" to false }
        var posts = 0
        var applied = 0
        RelayTextSync.exchangeReads(rows, { body ->
            if (++posts == 1) {
                assertEquals("seen", body.getJSONArray("read").getString(0))
                assertEquals(499, body.getJSONArray("check").length())
                JSONObject("""{"read":["tg:1:2","tg:1:500","unrequested"]}""")
            } else null
        }) { sent, matched ->
            applied++
            assertEquals(listOf("seen"), sent)
            assertEquals(listOf("tg:1:2"), matched)
        }
        assertEquals(2, posts)
        assertEquals(1, applied)
    }

    @Test
    fun malformedReplyLeavesOfflineReadsQueued() {
        RelayTextSync.exchangeReads(listOf("a" to true), { JSONObject() }) { _, _ -> fail() }
    }
}
