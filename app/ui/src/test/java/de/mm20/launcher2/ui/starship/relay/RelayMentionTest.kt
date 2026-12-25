package de.mm20.launcher2.ui.starship.relay

import org.junit.Assert.*
import org.junit.Test

class RelayMentionTest {
    @Test fun photoNotifications() {
        assertEquals("meanwhile", photoPreview("🖼️ meanwhile"))
        assertEquals("Photo", photoPreview("🖼 Photo"))
        assertEquals("keep 🖼 inside", photoPreview("keep 🖼 inside"))
    }

    @Test fun nativeMentionsSurviveOnlyUnrelatedEdits() {
        val tags = listOf(RelayTag(0, "Alice", "123@lid"), RelayTag(7, "Bob", "456@lid"))
        val old = "@Alice @Bob"
        val updated = "  👋 @Alice @Bob!"
        val moved = moveMentions(tags, old, "  👋 $old")
        assertEquals(listOf(2, 9), wireMentions(updated, moved).map { it.start })
        assertEquals(listOf("456@lid"), moveMentions(tags, old, "@Alix @Bob").map { it.recipient })
        assertEquals(listOf("123@lid"), moveMentions(tags, old, "@Alice @Bobby").map { it.recipient })
        assertTrue(moveMentions(tags, old, "").isEmpty())
    }

    @Test fun completion() {
        val member = RelayMember("Alice Smith", "alice_s")
        assertTrue(member.matches("SMI"))
        assertTrue(member.matches("_s"))
        assertNull(mentionToken("x@al", 4))
        assertEquals("@alice_s " to 9, mentionToken("@", 1)!!.complete("@", member))
        val draft = "👋 @alxx, hi"
        assertEquals("👋 @alice_s, hi" to 11, mentionToken(draft, 6)!!.complete(draft, member))
    }
}
