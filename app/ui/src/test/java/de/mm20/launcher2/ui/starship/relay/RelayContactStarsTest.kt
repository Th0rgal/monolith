package de.mm20.launcher2.ui.starship.relay

import org.junit.Assert.*
import org.junit.Test

class RelayContactStarsTest {
    @Test fun preserveThenFollowChanges() {
        for (pin in listOf(true, false)) for (star in listOf(true, false)) {
            assertEquals(pin || star, RelayContactStars.target(null, pin, star))
            assertEquals(pin, RelayContactStars.target(star, pin, star))
            assertEquals(star, RelayContactStars.target(pin, pin, star))
        }
    }

    @Test fun exactPersonalNumbersOnly() {
        val id = RelayIdentity(1, 2, RelayChannel.SMS, "123456789", "Person", "+123 456 789")
        val contact = RelayContact(2, "Person", listOf(id), null, 0, false)
        val owners = mapOf("123456789" to setOf(42L))
        assertEquals(42L, RelayContactStars.match(contact, owners))
        assertNull(RelayContactStars.match(contact, mapOf("123456789" to setOf(42L, 43L))))
        assertNull(RelayContactStars.match(contact, mapOf("0123456789" to setOf(42L))))
        assertNull(RelayContactStars.match(contact.copy(isArchived = true), owners))
        val group = id.copy(channel = RelayChannel.SIGNAL, externalKey = "group:42")
        assertNull(RelayContactStars.match(contact.copy(identities = listOf(id, group)), owners))
        val tg = id.copy(channel = RelayChannel.TELEGRAM, externalKey = "tg:123456789")
        assertNull(RelayContactStars.match(contact.copy(identities = listOf(tg)), owners))
    }
}
