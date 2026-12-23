package de.mm20.launcher2.ui.starship.paloma

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PalomaTurnLogicTest {

    private fun key(
        phase: PalomaPhase = PalomaPhase.Idle,
        run: Boolean = false,
        speaking: Boolean = false,
        external: Boolean = false,
        ms: Long = 10_000L,
    ) = palomaKeyAction(phase, run, speaking, external, ms)

    @Test
    fun keyTalksWhenIdleStopsWhenBusyAndSendsWhenListening() {
        assertEquals(PalomaKeyAction.Listen, key())
        assertEquals(PalomaKeyAction.Interrupt, key(speaking = true))
        assertEquals(PalomaKeyAction.Interrupt, key(run = true))
        assertEquals(PalomaKeyAction.Interrupt, key(PalomaPhase.ControllingPhone))
        assertEquals(PalomaKeyAction.FinishListening, key(PalomaPhase.Listening))
        assertEquals(PalomaKeyAction.Ignore, key(PalomaPhase.Listening, ms = 100))
        assertEquals(PalomaKeyAction.StopExternalAgent, key(PalomaPhase.ControllingPhone, external = true))
    }

    @Test
    fun listensAfterQuestionsByDefault() {
        val mode = PalomaAutoListenMode.fromPref(null, null)
        assertEquals(PalomaAutoListenMode.Questions, mode)
        assertTrue(mode.shouldListenAfter("Tu veux que je continue ?"))
        assertTrue(mode.shouldListenAfter("Shall I send it?\" 🙂"))
        assertFalse(mode.shouldListenAfter("Why? Because it rained."))
        assertEquals(PalomaAutoListenMode.Always, PalomaAutoListenMode.fromPref(null, true))
        assertFalse(PalomaAutoListenMode.Off.shouldListenAfter("Ok?"))
    }

    @Test
    fun chunkerNeverLosesTheLastSentence() {
        val c = PalomaSpeechChunker()
        assertEquals(emptyList<String>(), c.feed("Je lance un minuteur de dix minutes."))
        assertEquals("Je lance un minuteur de dix minutes.", c.flush())
        assertNull(c.flush())

        val text = "J'ai ouvert WhatsApp. Je vois trois messages, dont un de Alice. Je l'ouvre."
        val d = PalomaSpeechChunker()
        val spoken = text.chunked(7).flatMap { d.feed(it) } + listOfNotNull(d.flush())
        assertEquals(text, spoken.joinToString(" "))
    }

    @Test
    fun chunkerDrainsEverySentenceOfOneDelta() {
        val got = PalomaSpeechChunker().feed("This is the first one. This is the second one. This is ")
        assertEquals(listOf("This is the first one.", "This is the second one."), got)
    }

    @Test
    fun spotsCompletionClaims() {
        listOf(
            "J’ai lancé un minuteur de dix minutes.", "C'est envoyé !", "I've set the timer.", "Done.", "Message sent",
        ).forEach { assertTrue(it, claimsCompletedAction(it)) }
        listOf(
            "Je lance un minuteur.", "Il fait beau à Lisbonne.", "I can set a timer if you want.", "J'ai trouvé trois messages.",
        ).forEach { assertFalse(it, claimsCompletedAction(it)) }
    }

    @Test
    fun stuckGuardWarnsThenStopsAndResetsOnProgress() {
        val g = PalomaStuckGuard()
        val no = "Tapped #3. WARNING: screen unchanged."
        val v = List(6) { g.record("phone_tap", no) }
        assertEquals(PalomaStuckGuard.Verdict.Warn, v[2])
        assertEquals(PalomaStuckGuard.Verdict.Stop, v[5])

        val h = PalomaStuckGuard()
        repeat(5) { h.record("phone_tap", no) }
        h.record("phone_type", "Typed 'x' on display 0.")
        assertEquals(PalomaStuckGuard.Verdict.Stop, h.record("phone_tap", no))
        val k = PalomaStuckGuard()
        repeat(5) { k.record("phone_tap", no) }
        k.record("phone_tap", "Tapped. Screen updated:")
        assertEquals(PalomaStuckGuard.Verdict.Continue, k.record("phone_tap", no))
    }

    @Test
    fun otherVoicesAreIgnoredAndOwnerAnswersPass() {
        assertEquals(PalomaAddressee.Ignore, quickAddressee(PalomaVoiceMatch.Other, true, 1_000))
        assertEquals(PalomaAddressee.Reply, quickAddressee(PalomaVoiceMatch.Owner, true, 1_000))
        assertNull(quickAddressee(PalomaVoiceMatch.Owner, false, 1_000))
        assertNull(quickAddressee(PalomaVoiceMatch.Owner, true, 15_000))
        assertNull(quickAddressee(PalomaVoiceMatch.Unknown, true, 1_000))
        assertEquals(PalomaAddressee.Unsure, parseAddressee(" unsure."))
        assertNull(parseAddressee("maybe"))
    }

    @Test
    fun voiceprintLearnsDropsOutliersAndSeparatesSpeakers() {
        val me = floatArrayOf(1f, 0.1f, 0f)
        val me2 = floatArrayOf(1f, 0f, 0.1f)
        val other = floatArrayOf(0f, 1f, 0f)
        var s = emptyList<FloatArray>()
        assertEquals(PalomaVoiceMatch.Unknown, PalomaVoiceMath.match(s, me))
        for (p in listOf(me, other, me2, me)) s = PalomaVoiceMath.learn(s, p)
        assertEquals(3, s.size)
        s = PalomaVoiceMath.learn(s, me2)
        assertEquals(PalomaVoiceMatch.Owner, PalomaVoiceMath.match(s, me))
        assertEquals(PalomaVoiceMatch.Other, PalomaVoiceMath.match(s, other))
        assertEquals(s.size, PalomaVoiceMath.learn(s, other).size)
    }

    @Test
    fun textOnlyModelHandsImagesToTheVisionModel() {
        val image = JSONObject().put("role", "user").put(
            "content",
            JSONArray()
                .put(JSONObject().put("type", "text").put("text", "Screenshot:"))
                .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:x"))),
        )
        val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", "s")).put(image)
        assertEquals(PalomaModels.DEFAULT_MODEL, PalomaModelRouting.modelFor(PalomaModels.ERGO_MODEL, msgs))
        msgs.put(JSONObject().put("role", "assistant").put("content", "Seen"))
        assertEquals(PalomaModels.ERGO_MODEL, PalomaModelRouting.modelFor(PalomaModels.ERGO_MODEL, msgs))
        val clean = PalomaModelRouting.withoutImages(msgs)
        assertFalse(clean.toString().contains("image_url"))
        assertTrue(clean.getJSONObject(1).getString("content").startsWith("Screenshot:"))
        assertTrue(msgs.toString().contains("image_url"))
    }
}
