package de.mm20.launcher2.ui.starship.relay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayCoreUnitTest {
    @Test
    fun callNotificationsRequireDirectionOrMissedEvidence() {
        assertNull(RelayCalls.label("Outgoing voice call", false, false, false))
        assertNull(RelayCalls.label("Ongoing call", false, false, false))
        assertEquals("Missed video call", RelayCalls.label("Appel vidéo manqué", false, false, false))
        assertEquals("Incoming voice call", RelayCalls.label("", false, true, false))
        assertEquals("Missed call", RelayCalls.label("", true, false, false))
    }

    @Test
    fun stickerMarkersAreWholeLabels() {
        for (channel in listOf(RelayChannel.WHATSAPP, RelayChannel.SIGNAL, RelayChannel.TELEGRAM)) {
            for (label in listOf("💟 Sticker", "[Sticker]", "Sent a sticker", "Autocollant")) {
                assertTrue(RelayAttachments.isSticker(label))
                assertEquals(RelayAttachments.Kind.IMAGE, RelayAttachments.classify(channel, label).kind)
            }
        }
        assertFalse(RelayAttachments.isSticker("Sticker collection"))
        assertFalse(RelayAttachments.isSticker("[Sticker] my caption"))
    }


    private fun msg(
        id: Long,
        body: String,
        sender: String = "Alice",
        isOutgoing: Boolean = false,
        channel: RelayChannel = RelayChannel.WHATSAPP,
        kind: RelayAttachments.Kind = RelayAttachments.Kind.TEXT,
        ts: Long = 1_795_900_000_000L + id * 1000L,
    ) = RelayMessage(
        id = id,
        contactId = 1L,
        channel = channel,
        conversationKey = "conv",
        sender = sender,
        body = body,
        timestamp = ts,
        isOutgoing = isOutgoing,
        isReadLocally = true,
        isReadReceiptSent = true,
        kind = kind,
    )

    @Test
    fun sanitizeDisplayName_stripsBidiAndTilde() {
        assertEquals("Famille des 3 rivières", sanitizeDisplayName("\u2068Famille des 3 rivières\u2069"))
        assertEquals("Pedro Matias", sanitizeDisplayName("~\u202fPedro Matias"))
        assertEquals("Benjamin Flores", sanitizeDisplayName("  Benjamin\u00A0\u200E Flores  "))
    }

    @Test
    fun transactionalSmsHeuristic_separatesAlertsFromPeople() {
        fun smsId(key: String, phone: String = "") = listOf(
            RelayIdentity(1L, 1L, RelayChannel.SMS, key, key, phoneOrHandle = phone),
        )
        assertTrue(isTransactionalSmsSender("38601", smsId("38601"), "Your code is 492811"))
        assertTrue(isTransactionalSmsSender("888", smsId("888"), "Info"))
        assertTrue(isTransactionalSmsSender("AUTHMSG", smsId("AUTHMSG"), "Verification code 123456"))
        assertTrue(isTransactionalSmsSender("Curve", smsId("Curve"), "Card payment"))
        assertTrue(isTransactionalSmsSender("Revolut", smsId("Revolut"), "Login code"))
        assertFalse(isTransactionalSmsSender("Maman", smsId("+33612345678", "+33612345678"), "Coucou"))
        assertFalse(
            isTransactionalSmsSender(
                "Curve",
                listOf(RelayIdentity(1L, 1L, RelayChannel.TELEGRAM, "tg:12345", "Curve")),
                "Hello",
            ),
        )
    }

    @Test
    fun attachmentsClassifier_handlesWaTgSignalMedia() {
        val waVo = RelayAttachments.classify(RelayChannel.WHATSAPP, "① Sent a photo")
        assertEquals(RelayAttachments.Kind.IMAGE, waVo.kind)
        assertEquals(RelayAttachments.Ephemeral.VIEW_ONCE, waVo.ephemeral)
        assertEquals(RelayAttachments.State.PLACEHOLDER, waVo.state)

        val sgPhoto = RelayAttachments.classify(RelayChannel.SIGNAL, "📷 Nouilles sautées")
        assertEquals(RelayAttachments.Kind.IMAGE, sgPhoto.kind)
        assertEquals(RelayAttachments.State.PLACEHOLDER, sgPhoto.state)

        val sgVideo = RelayAttachments.classify(RelayChannel.SIGNAL, "🎥 Tarte tatin")
        assertEquals(RelayAttachments.Kind.VIDEO, sgVideo.kind)
        assertEquals(RelayAttachments.State.PLACEHOLDER, sgVideo.state)

        val tgVoice = RelayAttachments.classify(RelayChannel.TELEGRAM, "🎤 Voice message")
        assertEquals(RelayAttachments.Kind.AUDIO, tgVoice.kind)
        assertEquals(RelayAttachments.State.PLACEHOLDER, tgVoice.state)

        val waDoc = RelayAttachments.classify(RelayChannel.WHATSAPP, "[Document] invoice.pdf")
        assertEquals(RelayAttachments.Kind.DOCUMENT, waDoc.kind)
        assertEquals(RelayAttachments.State.PLACEHOLDER, waDoc.state)

        val plain = RelayAttachments.classify(RelayChannel.SIGNAL, "Oooh miam!!!")
        assertEquals(RelayAttachments.Kind.TEXT, plain.kind)
        assertEquals(RelayAttachments.State.FINAL, plain.state)
    }

    @Test
    fun reactionsParser_attachesWaLinkAndTgAndFrReactions() {
        val thread = listOf(
            msg(1, "Salut Alex, j'ai uploadé les photos sur Drive", isOutgoing = true),
            msg(2, "Reacted ❤️ to \"🔗 Alex\u00A0–\u00A0Google\u00A0Drive | Salut Alex, j'ai uploadé les photos…\"", sender = "Alex"),
            msg(3, "between thousands of languages this guy decided to speak facts", isOutgoing = true, channel = RelayChannel.TELEGRAM),
            msg(4, "❤ to your \"between thousands of languages this guy decided to speak facts\"", sender = "Benjamin Flores", channel = RelayChannel.TELEGRAM),
            msg(5, "A réagi 👍 à « between thousands of languages »", sender = "Sam", channel = RelayChannel.WHATSAPP),
        )
        val processed = RelayReactions.processThreadReactions(thread)
        assertEquals(listOf(1L, 3L), processed.displayMessages.map { it.id })
        assertEquals(listOf("❤️" to 1), processed.reactionsByMessageId[1L])
        assertEquals(listOf("❤" to 1, "👍" to 1), processed.reactionsByMessageId[3L])
    }

    @Test
    fun mediaClient_matchesIdsSignalGroupsTimeFallbackAndVideoMime() {
        val nowMs = 1_795_946_000_000L
        val items = listOf(
            RelayMediaClient.Item(
                msgId = "sg_1_100",
                chatJid = "group:abc123",
                senderJid = "+33600000001",
                tsUnix = 1_795_945_950L,
                mime = "image/jpeg; x-relay-kind=video",
                size = 24000L,
                sha256 = "a".repeat(64),
                state = "available",
                updatedUnix = 1_795_945_951L,
            ),
            RelayMediaClient.Item(
                msgId = "wa_vo_1",
                chatJid = "103521814864111@lid",
                senderJid = "103521814864111@lid",
                tsUnix = 1_795_945_500L,
                mime = "image/jpeg",
                size = 130665L,
                sha256 = "b".repeat(64),
                state = "available",
                updatedUnix = 1_795_945_501L,
            ),
        )

        val matchedSg = RelayMediaClient.match("group:abc123", 1_795_945_948_000L, items, now = { nowMs })
        assertNotNull(matchedSg)
        assertEquals("sg_1_100", matchedSg?.msgId)
        assertEquals(RelayAttachments.Kind.VIDEO, RelayMediaClient.mimeToAttachmentKind(matchedSg!!.mime))

        val matchedByTime = RelayMediaClient.matchByTime(1_795_945_505_000L, items, now = { nowMs })
        assertEquals("wa_vo_1", matchedByTime?.msgId)

        // Ambiguous time window returns null
        val dupItems = listOf(
            items[1],
            items[1].copy(msgId = "wa_vo_2", tsUnix = 1_795_945_502L),
        )
        assertNull(RelayMediaClient.matchByTime(1_795_945_505_000L, dupItems, now = { nowMs }))
    }

    @Test
    fun relayEdits_detectsEstebanUrlEditAndRoundTripsHistory() {
        val original = "Have you seen this https://x.com/superalesha/status/2126747754898579601?a=C_tJ73S2FBSHKImsJlg&s=20"
        val edited = "Have you seen this https://x.com/superalesha/status/2126747754898579601"
        assertTrue(RelayEdits.isLikelyEditOf(original, edited, 16_903L))

        // Mid-sentence typo correction
        assertTrue(
            RelayEdits.isLikelyEditOf(
                "Let's meet tomorrow morning at the cafe near the station",
                "Let's meet tomorrow afternoon at the cafe near the station",
                45_000L,
            ),
        )

        // Same timestamp update in place
        assertTrue(RelayEdits.isLikelyEditOf("ok", "ok!", 500L))

        // Unrelated consecutive messages must NOT fold
        assertFalse(RelayEdits.isLikelyEditOf("Nice!!", original, 3_400L))
        assertFalse(RelayEdits.isLikelyEditOf("See you tomorrow at 9", "Sounds good to me", 20_000L))

        // Multi-version JSON serialization round-trip (with quotes, newlines, backslashes)
        val hist1 = RelayEdits.appendVersion(emptyList(), "First \"draft\"\nline 2", 1_795_970_923_316L)
        val hist2 = RelayEdits.appendVersion(hist1, original, 1_795_970_930_000L)
        val raw = RelayEdits.serializeHistory(hist2)
        assertNotNull(raw)
        val parsed = RelayEdits.parseHistory(raw)
        assertEquals(2, parsed.size)
        assertEquals("First \"draft\"\nline 2", parsed[0].body)
        assertEquals(1_795_970_923_316L, parsed[0].timestamp)
        assertEquals(original, parsed[1].body)
    }

    @Test
    fun mobilePeerAuthAndIdempotentSmsOutboxRing() {
        assertTrue(RelayMobilePeerServer.constantTimeBearerMatches("Bearer secret-tok-123", "secret-tok-123"))
        assertTrue(RelayMobilePeerServer.constantTimeBearerMatches("bearer   secret-tok-123  ", "secret-tok-123"))
        assertFalse(RelayMobilePeerServer.constantTimeBearerMatches("Bearer wrong-tok", "secret-tok-123"))
        assertFalse(RelayMobilePeerServer.constantTimeBearerMatches(null, "secret-tok-123"))
        assertFalse(RelayMobilePeerServer.constantTimeBearerMatches("Bearer secret-tok-123", ""))

        val (dup1, csv1) = RelayMobilePeerServer.recordIdempotentKey("", "smsq_001", maxEntries = 3)
        assertFalse(dup1)
        assertEquals("smsq_001", csv1)

        val (dup2, csv2) = RelayMobilePeerServer.recordIdempotentKey(csv1, "smsq_001", maxEntries = 3)
        assertTrue(dup2)
        assertEquals("smsq_001", csv2)

        val (_, csv3) = RelayMobilePeerServer.recordIdempotentKey(csv2, "smsq_002", maxEntries = 3)
        val (_, csv4) = RelayMobilePeerServer.recordIdempotentKey(csv3, "smsq_003", maxEntries = 3)
        val (dup5, csv5) = RelayMobilePeerServer.recordIdempotentKey(csv4, "smsq_004", maxEntries = 3)
        assertFalse(dup5)
        assertEquals("smsq_002,smsq_003,smsq_004", csv5)

        val parsedSms = RelayTextSync.parseMessagesJson(
            """[{"msg_id":"sms:out:1","channel":"SMS","chat_jid":"33612345678","chat_phone":"33612345678","chat_name":"Claire","sender":"Thomas","text":"Sent from mobile","ts_unix":1796500120,"from_me":true}]""",
        )
        assertEquals(1, parsedSms.size)
        assertEquals("SMS", parsedSms[0].channel)
        assertTrue(parsedSms[0].fromMe)
        assertEquals("Sent from mobile", parsedSms[0].text)
    }
}
