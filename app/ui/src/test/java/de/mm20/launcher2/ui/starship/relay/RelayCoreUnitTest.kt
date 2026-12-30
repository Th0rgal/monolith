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
    fun incomingSmsAlertsSkipReadSentAndBackfilledRows() {
        assertTrue(shouldAlertSms(100, false, false, false))
        assertFalse(shouldAlertSms(100, true, false, false))
        assertFalse(shouldAlertSms(100, false, true, false))
        assertFalse(shouldAlertSms(100, false, false, true))
        assertFalse(shouldAlertSms(900001, false, false, false))
    }

    @Test
    fun persistentOutageWarnsOnceAndCanWarnAgainAfterRecovery() {
        assertFalse(shouldWarnConnection(29_999, "offline", ""))
        assertTrue(shouldWarnConnection(30_000, "offline", ""))
        assertFalse(shouldWarnConnection(60_000, "offline", "offline"))
        assertFalse(shouldWarnConnection(60_000, "", "offline"))
        assertTrue(shouldWarnConnection(30_000, "offline", ""))
    }

    @Test
    fun onlyWhatsAppStatusIsExcluded() {
        assertTrue(isWhatsAppStatus(RelayChannel.WHATSAPP, " Status@Broadcast "))
        assertFalse(isWhatsAppStatus(RelayChannel.TELEGRAM, "status@broadcast"))
        for (jid in listOf("123@broadcast", "123@g.us", "123@lid", "123@s.whatsapp.net")) {
            assertFalse(isWhatsAppStatus(RelayChannel.WHATSAPP, jid))
        }
    }


    @Test
    fun followMeasuredBottomOnlyWhilePinned() {
        val follow = ThreadFollow()
        assertEquals(ThreadFollow.Action.Wait, follow.action(false, true))
        follow.ready = true
        assertEquals(ThreadFollow.Action.Wait, follow.action(false, false))
        assertEquals(ThreadFollow.Action.Scroll, follow.action(false, true))
        assertEquals(ThreadFollow.Action.Wait, follow.action(true, true))
        follow.pinned = false
        assertEquals(ThreadFollow.Action.Wait, follow.action(false, true))
        assertEquals(ThreadFollow.Action.Wait, follow.action(true, false))
        assertEquals(ThreadFollow.Action.Pin, follow.action(false, false))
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

        val status = items[1].copy(chatJid = "status@broadcast")
        assertNull(RelayMediaClient.match(status.senderJid, status.tsUnix, listOf(status), now = { nowMs }))
        assertNull(RelayMediaClient.matchByTime(status.tsUnix, listOf(status), now = { nowMs }))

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

    @Test
    fun localReactionBelongsOnlyToItsTargetAndCanBeRemovedAcrossChannels() {
        for (channel in RelayChannel.entries) {
            val messages = listOf(msg(1, "same", channel = channel), msg(2, "same", channel = channel))
            val mine = RelayReactionEntry(2L, "Me", "❤️", true, 123L)
            val other = RelayReactionEntry(2L, "Alice", "❤️", false, 124L)
            val added = RelayReactions.processThreadReactions(messages, mapOf(2L to listOf(mine, other)))
            assertEquals(mapOf(2L to setOf("❤️")), added.myReactionsByMessageId)
            assertEquals(mapOf(2L to listOf("❤️" to 2)), added.reactionsByMessageId)
            val removed = RelayReactions.processThreadReactions(messages, mapOf(2L to listOf(other)))
            assertTrue(removed.myReactionsByMessageId.isEmpty())
            assertEquals(mapOf(2L to listOf("❤️" to 1)), removed.reactionsByMessageId)
        }
    }

    @Test
    fun mergedContactSearchFindsSmsAliasAndFormattedNumber() {
        val identities = listOf(
            RelayIdentity(1, 1, RelayChannel.SIGNAL, "conv1", "Alex"),
            RelayIdentity(2, 1, RelayChannel.SMS, "conv2", "Alex Mobile", "+33 6 12 34 56 78"),
        )
        val contact = RelayContact(1, "Alex", identities, null, 0, false)
        assertTrue(contact.matchesContactQuery("mobile"))
        assertTrue(contact.matchesContactQuery("612-3456"))
        assertFalse(contact.matchesContactQuery("Other"))
        val channels = RelayStore.canonicalIdentitiesByChannel(identities, null)
        assertEquals(listOf(RelayChannel.SIGNAL, RelayChannel.SMS), channels.map { it.channel })
        assertEquals("+33 6 12 34 56 78", channels.last().phoneOrHandle)
    }

    @Test
    fun smsStandbyWarnsEvenWithoutQueuedSends() {
        val idle = RelayBridgeClient.parseStatusJson(
            """{"bridges":[{"channel":"SMS","status":"standby","connected":false,"last_seen_unix":101,"queued_count":0}]}""",
        ).single()
        assertTrue(idle.needsAttention)
        assertEquals(101L, idle.lastSeenUnix)
        assertTrue(idle.copy(queuedCount = 1).needsAttention)
        assertTrue(idle.copy(status = "permission").needsAttention)
        assertTrue(idle.copy(channel = "TG", status = "offline").needsAttention)
    }

    @Test
    fun freshSmsHeartbeatWinsOverLateStandbyButExpires() {
        val old = RelayBridgeStatus("SMS", "Mobile SMS", "standby", false, "", "", false, false, lastSeenUnix = 100L)
        val fresh = old.copy(status = "connected", connected = true, lastSeenUnix = 150L)
        val signal = old.copy(channel = "SG", status = "offline")
        assertEquals(listOf(fresh, signal), reconcileSmsStatus(listOf(old, signal), fresh, 10L))
        assertEquals(listOf(old), reconcileSmsStatus(listOf(old), fresh, 45_000L))
        val newer = old.copy(lastSeenUnix = 151L, queuedCount = 2)
        assertEquals(listOf(newer), reconcileSmsStatus(listOf(newer), fresh, 100L))
    }

    @Test
    fun composerOffersSmsBeforeFirstTextAndKeepsRealSmsRoute() {
        val wa = RelayIdentity(1, 1, RelayChannel.WHATSAPP, "Alice", "Alice", "", "33612345678:4@s.whatsapp.net")
        val tg = RelayIdentity(2, 1, RelayChannel.TELEGRAM, "tg:123456789", "Alice", "33612345678")
        val sg = RelayIdentity(3, 1, RelayChannel.SIGNAL, "+447700900123", "Alice")
        val contact = RelayContact(1, "Alice", listOf(wa, tg, sg), null, 0, false)
        val options = contact.replyIdentities()
        assertEquals(wa, options.first())
        assertEquals(listOf("+33612345678", "+447700900123"),
            options.filter { it.channel == RelayChannel.SMS }.map { it.phoneOrHandle })
        assertEquals(3, contact.identities.size)
        val sms = RelayIdentity(4, 1, RelayChannel.SMS, "33612345678", "Alice", "+33 6 12 34 56 78")
        val updated = contact.copy(identities = listOf(wa, tg, sms)).replyIdentities()
        assertEquals(sms, updated.single { it.channel == RelayChannel.SMS })
        assertEquals("+33612345678", directSmsNumber(tg))
    }

    @Test
    fun smsNeverUsesGroupIdsUsernamesOrOpaqueAccountsAsNumbers() {
        val wa = RelayIdentity(1, 1, RelayChannel.WHATSAPP, "Alice", "Alice")
        assertNull(directSmsNumber(wa.copy(externalKey = "123456789@g.us", phoneOrHandle = "33612345678")))
        assertNull(directSmsNumber(wa.copy(externalKey = "987654321@lid", phoneOrHandle = "987654321")))
        assertEquals("+33612345678", directSmsNumber(wa.copy(externalKey = "987654321@lid", phoneOrHandle = "33612345678")))
        assertNull(directSmsNumber(wa.copy(channel = RelayChannel.TELEGRAM, externalKey = "tg:123456789", phoneOrHandle = "123456789")))
        assertNull(directSmsNumber(wa.copy(channel = RelayChannel.SIGNAL, externalKey = "group:abc", phoneOrHandle = "33612345678")))
        assertNull(directSmsNumber(wa.copy(channel = RelayChannel.SIGNAL, externalKey = "abc1234-56789", phoneOrHandle = "123456789")))
        assertNull(directSmsNumber(wa.copy(phoneOrHandle = "@alice123456789")))
    }

    @Test
    fun signalEditTargetsOnlyOriginalIdsInTheSameConversationAndSecond() {
        val id = "sg:42:1770000038113:edit:1770000038"
        assertEquals("sg:42:1770000000[0-9][0-9][0-9]", RelayEdits.signalTargetGlob(id, 1770000000000L))
        assertNull(RelayEdits.signalTargetGlob("sg:*:42:edit:50", 1770000000000L))
    }

    @Test
    fun editSyncPreservesExactMessageId() {
        val event = RelayTextSync.parseMessagesJson(
            """[{"msg_id":"relay-edit:1:tg:out:9","channel":"TG","chat_jid":"tg:123","ts_unix":1770000010,"from_me":true,"text":"updated","edited_target_ts":1770000000,"edited_target_id":"tg:out:9"}]""",
        ).single()
        assertTrue(event.fromMe)
        assertEquals("tg:out:9", event.editedTargetId)
        assertEquals(1770000000L, event.editedTargetTs)
        assertEquals("updated", event.text)
    }

    @Test
    fun telegramReactionSyncPreservesExactTargetAndDirection() {
        val event = RelayTextSync.parseMessagesJson(
            """[{"msg_id":"tg:react:100:123:9","channel":"TG","chat_jid":"tg:123","ts_unix":1770000010,"from_me":true,"reaction_emoji":"❤️","reaction_remove":true,"reaction_target_ts":1770000000,"reaction_target_id":"tg:123:9","reaction_target_body":"Hello","reaction_target_from_me":false}]""",
        ).single()
        assertTrue(event.reactionRemove)
        assertEquals("tg:123:9", event.reactionTargetId)
        assertEquals("Hello", event.reactionTargetBody)
        assertEquals(false, event.reactionTargetFromMe)
    }
}
