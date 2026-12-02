package de.mm20.launcher2.ui.starship.paloma

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PalomaSessionStoreTest {

    private fun tempFile(): File = File.createTempFile("paloma_sessions_test_", ".json").apply {
        delete()
        deleteOnExit()
    }

    @Test
    fun quickModeResumesWithin12HoursAndStartsNewAfter12Hours() {
        val f = tempFile()
        var now = 1_000_000_000L
        val store = PalomaSessionStore(f) { now }

        val first = store.prepareQuickModeSession()
        store.setActiveModel(PalomaModels.OBLITERATED_MODEL)
        store.appendMessage(PalomaMessage(id = 1L, role = "user", text = "Bonjour Paloma", timestampMs = now))

        // 11h 59m later: still within 12h -> resumes same session & model
        now += PalomaSessionStore.QUICK_MODE_RESUME_WINDOW_MS - 60_000L
        val resumed = store.prepareQuickModeSession()
        assertEquals(first.id, resumed.id)
        assertEquals(PalomaModels.OBLITERATED_MODEL, resumed.model)
        assertEquals(1, resumed.messages.size)

        // 12h 01m after last message -> automatically starts a new session
        now += 120_000L
        val fresh = store.prepareQuickModeSession()
        assertNotEquals(first.id, fresh.id)
        assertEquals(PalomaModels.DEFAULT_MODEL, fresh.model)
        assertTrue(fresh.messages.isEmpty())
        assertEquals(2, store.sessionsOrdered().size)
    }

    @Test
    fun perSessionModelPersistsAcrossSwitchesAndReload() {
        val f = tempFile()
        var now = 2_000_000_000L
        val store = PalomaSessionStore(f) { now }

        val s1 = store.createNewSession()
        store.setActiveModel(PalomaModels.OBLITERATED_MODEL)
        store.appendMessage(PalomaMessage(id = 10L, role = "user", text = "Session one prompt", timestampMs = now))

        now += 5_000L
        val s2 = store.createNewSession()
        assertEquals(PalomaModels.DEFAULT_MODEL, s2.model)
        store.appendMessage(PalomaMessage(id = 20L, role = "user", text = "Session two prompt", timestampMs = now))

        // Reload from disk in a brand-new store instance
        val reloaded = PalomaSessionStore(f) { now }
        assertEquals(s2.id, reloaded.activeSession().id)
        assertEquals(PalomaModels.DEFAULT_MODEL, reloaded.activeSession().model)

        val switched = reloaded.selectSession(s1.id)
        assertNotNull(switched)
        assertEquals(PalomaModels.OBLITERATED_MODEL, switched!!.model)
        assertEquals("Session one prompt", switched.title)
        assertEquals(1, switched.messages.size)
    }

    @Test
    fun deleteSessionFallsBackToNextOrCreatesFresh() {
        val f = tempFile()
        var now = 3_000_000_000L
        val store = PalomaSessionStore(f) { now }

        val s1 = store.createNewSession()
        store.appendMessage(PalomaMessage(id = 1L, role = "user", text = "First", timestampMs = now))
        now += 1_000L
        val s2 = store.createNewSession()
        store.appendMessage(PalomaMessage(id = 2L, role = "user", text = "Second", timestampMs = now))

        val afterDeleteActive = store.deleteSession(s2.id)
        assertEquals(s1.id, afterDeleteActive.id)
        assertEquals(1, store.sessionsOrdered().size)

        val afterDeleteLast = store.deleteSession(s1.id)
        assertNotEquals(s1.id, afterDeleteLast.id)
        assertTrue(afterDeleteLast.messages.isEmpty())
        assertEquals(1, store.sessionsOrdered().size)
    }
}
