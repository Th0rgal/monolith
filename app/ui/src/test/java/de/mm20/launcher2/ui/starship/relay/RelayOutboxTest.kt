package de.mm20.launcher2.ui.starship.relay

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArrayList

class RelayOutboxTest {
    @Test fun slowFirstSendDoesNotBlockSavingOrOtherThreads() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val queue = RelaySendQueue(scope)
        val release = CountDownLatch(1)
        val other = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val sent = CopyOnWriteArrayList<Long>()
        try {
            queue.enqueue(1, { 10L }) { release.await(5, TimeUnit.SECONDS); sent.add(it) }
            val saved = queue.enqueue(1, { 11L }) { sent.add(it); finished.countDown() }
            queue.enqueue(2, { 12L }) { other.countDown() }
            assertEquals(11L, withTimeout(3000) { saved.await() })
            assertTrue(other.await(3, TimeUnit.SECONDS))
            assertTrue(sent.isEmpty())
            release.countDown()
            assertTrue(finished.await(3, TimeUnit.SECONDS))
            assertEquals(listOf(10L, 11L), sent)
        } finally { release.countDown(); scope.cancel() }
    }

    @Test fun failedWriteCannotDispatchOrBlockNextSend() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val queue = RelaySendQueue(scope)
        val sent = CopyOnWriteArrayList<Long>()
        val finished = CountDownLatch(1)
        queue.enqueue(1, { error("disk full") }) { sent.add(it) }
        queue.enqueue(1, { 20L }) { sent.add(it); finished.countDown() }
        assertTrue(finished.await(3, TimeUnit.SECONDS))
        assertEquals(listOf(20L), sent)
        scope.cancel()
    }

    @Test fun smsRequiresAllDistinctParts() {
        val results = SmsResults(2)
        results.record(1, true)
        results.record(1, true)
        assertTrue(results.await(0)!!.contains("unconfirmed"))
        results.record(0, true)
        assertNull(results.await(0))
    }

    @Test fun partialSmsIsUncertainAndRejectedSmsFails() {
        val mixed = SmsResults(2)
        mixed.record(0, true)
        mixed.record(1, false)
        assertTrue(mixed.await(0)!!.contains("unconfirmed"))
        val failed = SmsResults(1)
        failed.record(0, false)
        assertTrue(failed.await(0)!!.contains("SMS failed"))
    }

    @Test fun equalBodiesAreNotReceiptsAndLateChangesCannotRegressConfirmation() {
        val a = RelayMessage(-1, 1, RelayChannel.SIGNAL, "test", "me", "same", 123, true, true, true,
            state = RelayAttachments.State.SENDING, clientId = "one")
        val b = a.copy(id = -2, clientId = "two")
        val sent = a.copy(id = 10, state = RelayAttachments.State.FINAL)
        assertEquals(listOf(sent, b), mergeSends(listOf(sent), listOf(a, b)))
        val saved = b.copy(id = 11)
        assertEquals(listOf(sent, saved), mergeSends(listOf(sent, saved), listOf(sent, saved)))
        val ack = saved.copy(state = RelayAttachments.State.FINAL)
        assertEquals(listOf(sent, ack), mergeSends(listOf(sent, saved), listOf(ack)))
    }

    @Test fun rapidIdenticalMessagesStayInFifoOrder() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val q = RelaySendQueue(scope)
        val recorded = CopyOnWriteArrayList<Long>()
        val done = CompletableDeferred<Unit>()
        repeat(100) { n -> q.enqueue(1, { n.toLong() }) {
            if (it % 10 == 0L) delay(2)
            recorded += it
            if (it == 99L) done.complete(Unit)
        } }
        withTimeout(5000) { done.await() }
        assertEquals((0L..99L).toList(), recorded)
        scope.cancel()
    }
}
