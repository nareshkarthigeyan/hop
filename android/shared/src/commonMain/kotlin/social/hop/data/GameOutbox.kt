package social.hop.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatAppKind
import social.hop.data.model.ChatItem
import social.hop.data.model.FeedId
import java.io.File

/**
 * fix091: game moves on their way. A move is written to this phone's disk the moment it's made,
 * then sent by one worker in the app's own scope, in the order they were made. Closing the game
 * (or the chat) can't cancel it, and if the app is killed before the core has it, it goes out
 * the next time Hop opens (once only: the core is asked first whether it already has it, by the
 * move's "mid"). A move the core refuses stays here, marked failed, until it's retried or dropped.
 *
 * Once the core has a move, it's in my feed (SQLite, committed before the call returns) and the
 * entry is gone; from then on the move's record carries its delivery tick.
 */
class GameOutbox(
    private val backend: HopBackend,
    private val scope: CoroutineScope,
    private val file: File?,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Told about each chat a move went out in (open views reload). */
    private val onSent: (String) -> Unit = {},
) {
    data class Entry(
        val mid: String,
        val chat: String,
        val card: String,
        val data: String,
        val at: Long,
        val failed: Boolean = false,
        val error: String? = null,
        /** Read back from disk: the app stopped while it was on its way. */
        val restored: Boolean = false,
    )

    private val lock = Any()
    private val _entries = MutableStateFlow(load())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()
    private val queue = Channel<String>(Channel.UNLIMITED)
    private val waiters = HashMap<String, CompletableDeferred<Boolean>>()

    init {
        scope.launch { for (mid in queue) deliver(mid) }
    }

    /** Writes [m] down and queues it. Returns at once; the board shows it as sending. */
    fun send(chat: String, card: String, m: JSONObject): Entry {
        GameRecords.stamp(m, null)
        val e = Entry(m.getString("mid"), chat, card, m.toString(), clock())
        update { it + e }
        queue.trySend(e.mid)
        return e
    }

    /** [send], then waits until the core has it (true) or refused it (false). */
    suspend fun sendAndWait(chat: String, card: String, m: JSONObject): Boolean {
        GameRecords.stamp(m, null)
        val done = CompletableDeferred<Boolean>()
        synchronized(lock) { waiters[m.getString("mid")] = done }
        send(chat, card, m)
        return done.await()
    }

    fun retry(mid: String) {
        update { l -> l.map { if (it.mid == mid) it.copy(failed = false, error = null) else it } }
        queue.trySend(mid)
    }

    fun discard(mid: String) = update { l -> l.filterNot { it.mid == mid } }

    /** Sends what was on its way when the app last stopped (call once the node is open). */
    fun resume() {
        entries.value.filter { !it.failed }.forEach { queue.trySend(it.mid) }
    }

    private suspend fun deliver(mid: String) {
        val e = entries.value.firstOrNull { it.mid == mid && !it.failed } ?: return
        if (e.restored && runCatching { alreadySent(e) }.getOrDefault(false)) {
            finish(e, true)
            return
        }
        val r = runCatching { backend.chatAppSend(e.chat, e.card, ChatAppKind.GAME_MOVE, e.data) }
        if (r.isSuccess) {
            finish(e, true)
        } else {
            update { l -> l.map { if (it.mid == mid) it.copy(failed = true, error = r.exceptionOrNull()?.message, restored = false) else it } }
            synchronized(lock) { waiters.remove(mid) }?.complete(false)
        }
    }

    private fun finish(e: Entry, ok: Boolean) {
        update { l -> l.filterNot { it.mid == e.mid } }
        synchronized(lock) { waiters.remove(e.mid) }?.complete(ok)
        onSent(e.chat)
    }

    /** Did the core take [e] before the app stopped? (Its record is on the card.) */
    private suspend fun alreadySent(e: Entry): Boolean =
        backend.chatMessages(e.chat, 2000).firstOrNull { it.id == e.card }?.apps.orEmpty()
            .any { it.fromMe && it.kind == ChatAppKind.GAME_MOVE && runCatching { JSONObject(it.data).optString("mid") }.getOrNull() == e.mid }

    private fun update(f: (List<Entry>) -> List<Entry>) = synchronized(lock) {
        val next = f(_entries.value)
        _entries.value = next
        save(next)
    }

    private fun save(l: List<Entry>) {
        val f = file ?: return
        runCatching {
            val a = JSONArray()
            l.forEach { e ->
                a.put(JSONObject().put("mid", e.mid).put("chat", e.chat).put("card", e.card).put("data", e.data).put("at", e.at).put("failed", e.failed).put("error", e.error ?: ""))
            }
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            java.io.FileOutputStream(tmp).use { out ->
                out.write(a.toString().toByteArray())
                out.fd.sync()
            }
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
        }
    }

    private fun load(): List<Entry> {
        val f = file?.takeIf { it.exists() } ?: return emptyList()
        return runCatching {
            val a = JSONArray(f.readText())
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Entry(o.getString("mid"), o.getString("chat"), o.getString("card"), o.getString("data"), o.getLong("at"), o.optBoolean("failed"), o.optString("error").ifEmpty { null }, restored = true)
            }
        }.getOrDefault(emptyList())
    }

    companion object {
        /** Each queued move of [card] (not failed) as a record of mine, after the card's own records. */
        fun pendingRecords(entries: List<Entry>, card: String, me: FeedId?, held: List<ChatApp>): List<ChatApp> {
            if (me == null) return emptyList()
            val sent = held.filter { it.fromMe }.mapNotNull { runCatching { JSONObject(it.data).optString("mid") }.getOrNull() }.toSet()
            return entries.filter { it.card == card && !it.failed && it.mid !in sent }.mapIndexed { i, e ->
                ChatApp(me, true, e.at, Long.MAX_VALUE / 2 + i, ChatAppKind.GAME_MOVE, e.data)
            }
        }
    }
}

/** fix091: [this] card with my moves that are still on their way played on it. */
fun ChatItem.withOutbox(entries: List<GameOutbox.Entry>, me: FeedId?): ChatItem {
    if (entries.none { it.card == id }) return this
    val extra = GameOutbox.pendingRecords(entries, id, me, apps)
    return if (extra.isEmpty()) this else copy(apps = apps + extra)
}
