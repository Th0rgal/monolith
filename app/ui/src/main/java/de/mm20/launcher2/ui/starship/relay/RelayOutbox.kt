package de.mm20.launcher2.ui.starship.relay

import android.content.Context
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import org.json.JSONArray

/** Serialize dispatch per thread, but let later drafts reach disk during a slow request. */
internal class RelaySendQueue(private val scope: CoroutineScope) {
    private val tails = mutableMapOf<Long, Job>()
    private val writer = Dispatchers.IO.limitedParallelism(1)

    @Synchronized
    fun enqueue(thread: Long, save: () -> Long, send: suspend (Long) -> Unit): Deferred<Long> {
        val saved = scope.async(writer) { save() }
        val previous = tails[thread]
        val job = scope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            val id = try { saved.await() } catch (_: Exception) { return@launch }
            send(id)
        }
        tails[thread] = job
        job.invokeOnCompletion { synchronized(this) { tails.remove(thread, job) } }
        job.start()
        return saved
    }
}

internal fun mergeSends(rows: List<RelayMessage>, changes: List<RelayMessage>): List<RelayMessage> {
    if (changes.isEmpty()) return rows
    val pending = changes.associateBy { it.clientId }.toMutableMap()
    val result = rows.map { row ->
        val patch = pending.remove(row.clientId)
        if (row.state.isLocalSend && patch != null) patch else row
    }
    val tail = rows.lastOrNull()?.id ?: 0L
    return (result + pending.values.filter { it.id < 0 || it.id > tail || it.state.isLocalSend }).takeLast(200)
}

internal object RelayOutbox {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = RelaySendQueue(scope)
    private val temporary = java.util.concurrent.atomic.AtomicLong()
    private val threads = java.util.concurrent.ConcurrentHashMap<Long, MutableStateFlow<List<RelayMessage>>>()
    fun changes(cid: Long) = threads.computeIfAbsent(cid) { MutableStateFlow(emptyList()) }

    data class Media(val path: String, val filename: String, val mime: String,
                     val caption: String, val seconds: Int, val kind: RelayAttachments.Kind)

    private val copies = Dispatchers.IO.limitedParallelism(2)
    fun prepare(context: Context, uri: android.net.Uri): Deferred<Media> {
        val app = context.applicationContext
        return scope.async(copies) { RelayBridgeClient.prepareAttachment(app, uri) }
    }

    fun discard(staged: Deferred<Media>?) {
        if (staged != null) scope.launch { runCatching { java.io.File(staged.await().path).delete() } }
    }

    fun publish(m: RelayMessage) {
        if (m.clientId == null) return
        changes(m.contactId).update { old ->
            val idx = old.indexOfFirst { it.clientId == m.clientId }
            if (idx < 0) (old + m).takeLast(200) else old.toMutableList().apply { set(idx, m) }
        }
    }

    private fun encode(t: RelayIdentity, tags: List<RelayTag>, media: Media?) = JSONObject().apply {
        put("id", t.id)
        put("name", t.rawTitle)
        put("phone", t.phoneOrHandle)
        put("key", t.externalKey)
        put("tags", JSONArray().apply {
            tags.forEach { put(JSONArray().put(it.start).put(it.handle).put(it.recipient)) }
        })
        if (media != null) {
            put("nameOnDisk", media.filename)
            put("mime", media.mime)
            put("caption", media.caption)
            put("seconds", media.seconds)
        }
    }.toString()

    fun retry(context: Context, m: RelayMessage) {
        val app = context.applicationContext
        queue.enqueue(m.contactId, { m.id }) {
            RelayStore.retryFailed(app, m.id)?.let { dispatch(app, m, it) }
        }
    }

    private fun checkReceipt(app: Context, m: RelayMessage) {
        if (m.channel == RelayChannel.SMS) return
        scope.launch {
            val key = m.clientId ?: return@launch
            for (wait in listOf(1000L, 5000L, 30000L)) {
                delay(wait)
                if (RelayStore.getMessageById(app, m.id)?.state != RelayAttachments.State.UNCONFIRMED) return@launch
                val remote = RelayBridgeClient.receipt(app, key, m.channel.code) ?: continue
                RelayStore.confirmReceipt(app, m, remote)
                return@launch
            }
        }
    }

    fun recover(app: Context) {
        scope.launch { RelayStore.awaitingReceipt(app).forEach { checkReceipt(app, it) } }
        for ((m, payload) in RelayStore.queued(app)) {
            queue.enqueue(m.contactId, { m.id }) {
                dispatch(app, m, payload)
            }
        }
    }

    fun enqueue(context: Context, contactId: Long, target: RelayIdentity, text: String,
                sender: String, quote: String, mentions: List<RelayTag> = emptyList(),
                media: Media? = null): Deferred<Long> {
        val app = context.applicationContext
        val key = java.util.UUID.randomUUID().toString()
        val m = RelayMessage(temporary.decrementAndGet(), contactId, target.channel, target.conversationKey,
            "Thomas", text.trim(), System.currentTimeMillis(), true, true, true,
            kind = media?.kind ?: RelayAttachments.Kind.TEXT, mediaPath = media?.path,
            state = RelayAttachments.State.SENDING, replyToSender = sender.ifBlank { null },
            replyToText = quote.ifBlank { null }, clientId = key)
        publish(m)
        val payload = encode(target, mentions, media)
        val saved = queue.enqueue(contactId, save = {
            RelayStore.recordOutgoingMessage(app, contactId, target.channel, target.conversationKey,
                m.body, sender, quote, kind = m.kind, mediaPath = m.mediaPath, queued = true,
                now = m.timestamp, clientId = key, dispatchJson = payload)
        }) { id -> dispatch(app, m.copy(id = id), payload) }
        saved.invokeOnCompletion { error ->
            if (error != null) changes(contactId).update { rows -> rows.filterNot { it.clientId == key } }
        }
        return saved
    }

    private suspend fun dispatch(app: Context, m: RelayMessage, payload: String) {
        val id = m.id
        var backoff = 2000L
        while (currentCoroutineContext().isActive) {
            if (!RelayStore.transitionSend(app, id, RelayAttachments.State.SENDING)) return
            try {
                val json = JSONObject(payload)
                val target = RelayIdentity(json.getLong("id"), m.contactId, m.channel, m.conversationKey,
                    json.getString("name"), json.getString("phone"), json.getString("key"))
                val tags = json.getJSONArray("tags")
                val mentions = List(tags.length()) { i ->
                    val tag = tags.getJSONArray(i)
                    RelayTag(tag.getInt(0), tag.getString(1), tag.getString(2))
                }
                val key = requireNotNull(m.clientId)
                val (ok, reason) = if (m.mediaPath == null) {
                    RelayNotificationIngestor.sendReplyBlocking(app, m.contactId, target, m.body,
                        m.replyToSender.orEmpty(), m.replyToText.orEmpty(), id, m.timestamp, mentions, key)
                } else {
                    val result = RelayBridgeClient.sendMediaBlocking(app, m.channel.code,
                        target.externalKey.ifBlank { m.conversationKey }, target.phoneOrHandle, target.rawTitle,
                        java.io.File(m.mediaPath), json.getString("nameOnDisk"), json.getString("mime"),
                        json.getString("caption"), json.getInt("seconds"), key)
                    if (result.ok) RelayStore.recordOutgoingMessage(app, m.contactId, m.channel,
                        m.conversationKey, m.body, kind = m.kind, mediaPath = m.mediaPath, pendingId = id,
                        now = m.timestamp, gatewayId = result.msgId.takeIf { it.isNotBlank() }?.let {
                            "${m.channel.code.lowercase()}:out:$it" }.orEmpty())
                    result.ok to result.error
                }
                if (ok) return
                if (reason == "Offline before dispatch") {
                    if (!RelayStore.transitionSend(app, id, RelayAttachments.State.QUEUED)) return
                    delay(backoff)
                    backoff = (backoff * 2).coerceAtMost(60000)
                    continue
                }
                val state = if (reason.orEmpty().contains("unconfirmed", true))
                    RelayAttachments.State.UNCONFIRMED else RelayAttachments.State.FAILED
                if (state == RelayAttachments.State.UNCONFIRMED) checkReceipt(app, m)
                if (RelayStore.transitionSend(app, id, state)) scope.launch(Dispatchers.Main) {
                    Toast.makeText(app, reason ?: "Send failed", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                Log.w("RelayOutbox", "Send interrupted: ${e.javaClass.simpleName}")
                RelayStore.transitionSend(app, id, RelayAttachments.State.UNCONFIRMED)
                checkReceipt(app, m)
            }
            return
        }
    }
}
