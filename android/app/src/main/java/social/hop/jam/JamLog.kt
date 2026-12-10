package social.hop.jam

import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/**
 * A Jam's chat, saved on this phone when someone tapped "Save chat" after leaving. It shows in
 * that conversation as one collapsed entry ("Jam · 42 min · 18 messages"). Never sent anywhere.
 */
data class JamLog(
    val id: String,
    val chat: String,
    val title: String,
    val startedAt: Long,
    val endedAt: Long,
    val lines: List<Line>,
    /** Songs it played through (0 when unknown, as in logs saved before this was kept). */
    val songs: Int = 0,
) {
    data class Line(val name: String, val fromMe: Boolean, val text: String, val ts: Long)

    val minutes: Long get() = ((endedAt - startedAt).coerceAtLeast(0) + 30_000) / 60_000

    /** "Jam · 42 min · 18 messages". */
    val summary: String get() {
        val m = minutes.coerceAtLeast(1)
        val n = lines.size
        return "Jam · $m min · $n ${if (n == 1) "message" else "messages"}"
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("chat", chat).put("title", title).put("start", startedAt).put("end", endedAt).put("songs", songs)
        .put("lines", JSONArray().apply { lines.forEach { put(JSONObject().put("n", it.name).put("m", it.fromMe).put("t", it.text).put("ts", it.ts)) } })

    companion object {
        fun of(s: JamEndedSession): JamLog = JamLog(
            id = "${s.chat.hashCode().toUInt().toString(36)}-${s.endedAt}",
            chat = s.chat,
            title = s.title,
            startedAt = s.startedAt,
            endedAt = s.endedAt,
            lines = s.lines.map { Line(if (it.fromMe) "You" else it.author.name, it.fromMe, it.text, it.ts) },
            songs = s.songs,
        )

        fun fromJson(o: JSONObject): JamLog? = runCatching {
            val a = o.getJSONArray("lines")
            JamLog(
                o.getString("id"), o.getString("chat"), o.optString("title"), o.getLong("start"), o.getLong("end"),
                (0 until a.length()).map { i -> a.getJSONObject(i).let { Line(it.getString("n"), it.optBoolean("m"), it.getString("t"), it.getLong("ts")) } },
                o.optInt("songs", 0),
            )
        }.getOrNull()
    }
}

/** Saved Jam chats, per conversation. */
abstract class JamLogStore {
    private val _all = MutableStateFlow<List<JamLog>>(emptyList())
    val all: StateFlow<List<JamLog>> = _all.asStateFlow()
    private var loaded = false

    protected abstract fun read(): List<JamLog>
    protected abstract fun write(logs: List<JamLog>)

    private fun ensure() {
        synchronized(this) {
            if (loaded) return
            loaded = true
            _all.value = runCatching { read() }.getOrDefault(emptyList())
        }
    }

    fun forChat(chat: String): Flow<List<JamLog>> {
        ensure()
        return all.map { l -> l.filter { it.chat == chat } }
    }

    fun add(log: JamLog) {
        ensure()
        synchronized(this) {
            _all.update { (it.filter { o -> o.id != log.id } + log).takeLast(MAX_LOGS) }
            runCatching { write(_all.value) }
        }
    }

    fun remove(id: String) {
        ensure()
        synchronized(this) {
            _all.update { l -> l.filter { it.id != id } }
            runCatching { write(_all.value) }
        }
    }

    class Memory : JamLogStore() {
        override fun read(): List<JamLog> = emptyList()
        override fun write(logs: List<JamLog>) {}
    }

    /** A small JSON file in the app's private storage, rewritten whole on each change. */
    class FileStore(private val file: File) : JamLogStore() {
        override fun read(): List<JamLog> {
            if (!file.exists()) return emptyList()
            val a = JSONArray(file.readText())
            return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(JamLog::fromJson) }
        }

        override fun write(logs: List<JamLog>) {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(JSONArray().apply { logs.forEach { put(it.toJson()) } }.toString())
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }

    companion object {
        const val MAX_LOGS = 200
    }
}
