package social.hop.jam

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import social.hop.data.model.JamLimits
import social.hop.data.model.JamTrack
import social.hop.data.model.JamTrackInput

/** A song in my library: a YouTube video and what it says about itself. */
data class Song(
    val videoId: String,
    val title: String,
    val artist: String,
    /** 0 when unknown. */
    val durationMs: Long = 0,
    /** Null: YouTube's usual thumbnail for [videoId]. */
    val thumbnail: String? = null,
) {
    val thumbnailUrl: String get() = thumbnail ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
    val link: String get() = "https://youtu.be/$videoId"

    fun toInput(): JamTrackInput = JamTrackInput(videoId, title.take(100), artist.take(60), durationMs)

    companion object {
        fun of(t: JamTrackInput) = Song(t.videoId, t.title, JamKeepGoing.clean(t.artist), t.durationMs)
        fun of(t: JamTrack) = Song(t.videoId, t.title, JamKeepGoing.clean(t.artist), t.durationMs)
    }
}

/** A song a Jam I was in played: [by] who added it ("" for me). */
data class PlayedSong(val song: Song, val at: Long, val by: String = "", val byMe: Boolean = true)

/** One of my playlists. [source]: the YouTube playlist it was imported from, if any. */
data class Playlist(
    val id: String,
    val name: String,
    val songs: List<Song>,
    val createdAt: Long,
    val updatedAt: Long,
    val source: String? = null,
) {
    /** "Road trip · 24 videos". */
    val summary: String get() = "$name · ${songCount(songs.size)}"
}

fun songCount(n: Int): String = if (n == 1) "1 video" else "${String.format(java.util.Locale.US, "%,d", n)} videos"

data class MusicLibraryState(
    val saved: List<Song> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    /** Most recent first. */
    val recent: List<PlayedSong> = emptyList(),
) {
    val savedIds: Set<String> by lazy { saved.mapTo(HashSet()) { it.videoId } }

    /** Songs friends added in Jams I was in, most recent first, each once. */
    val fromFriends: List<PlayedSong> get() = recent.filter { !it.byMe }.distinctBy { it.song.videoId }

    fun playlist(id: String): Playlist? = playlists.firstOrNull { it.id == id }
}

/**
 * My music library (#125): saved songs, playlists and the songs Jams played, kept on this phone
 * only, as one JSON file in the app's private storage (gone with the account, like Jam's saved
 * chats). Nothing here is sent anywhere unless I share a playlist into a chat.
 */
class MusicLibrary(
    private val store: Store = Store.Memory(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** Writes the file off the caller's thread; tests write at once. */
    private val writer: (Runnable) -> Unit = { it.run() },
    private val newId: () -> String = { java.util.UUID.randomUUID().toString().take(12) },
) {
    private val _state = MutableStateFlow(MusicLibraryState())
    val state: StateFlow<MusicLibraryState> get() {
        ensure()
        return _state.asStateFlow()
    }
    private var loaded = false
    private val lock = Any()
    private var version = 0L
    private var written = 0L

    private fun ensure() {
        synchronized(lock) {
            if (loaded) return
            loaded = true
            _state.value = runCatching { store.read() }.getOrNull() ?: MusicLibraryState()
        }
    }

    val current: MusicLibraryState get() = state.value

    private fun change(f: (MusicLibraryState) -> MusicLibraryState) {
        ensure()
        val snapshot: MusicLibraryState
        val v: Long
        synchronized(lock) {
            val next = f(_state.value)
            if (next == _state.value) return
            _state.value = next
            snapshot = next
            v = ++version
        }
        writer(Runnable {
            synchronized(store) {
                // A newer change already wrote (or will): this one is stale.
                if (v < written) return@Runnable
                written = v
                runCatching { store.write(snapshot) }
            }
        })
    }

    fun isSaved(videoId: String): Boolean = videoId in current.savedIds

    /** Saves [song] (newest first) or, if saved, takes it out. Returns whether it's saved now. */
    fun toggleSave(song: Song): Boolean {
        val was = isSaved(song.videoId)
        if (was) unsave(song.videoId) else save(listOf(song))
        return !was
    }

    fun save(songs: List<Song>) = change { s ->
        val add = songs.map(::clean).distinctBy { it.videoId }.filter { it.videoId !in s.savedIds }
        s.copy(saved = (add.asReversed() + s.saved).take(MAX_SAVED))
    }

    fun unsave(videoId: String) = change { s -> s.copy(saved = s.saved.filter { it.videoId != videoId }) }

    /** A new playlist named [name] (made unique among mine) holding [songs]. Null if there are too many. */
    fun createPlaylist(name: String, songs: List<Song> = emptyList(), source: String? = null): Playlist? {
        var made: Playlist? = null
        change { s ->
            if (s.playlists.size >= MAX_PLAYLISTS) return@change s
            val now = clock()
            val p = Playlist(newId(), uniqueName(name, s.playlists), songs.map(::clean).take(MAX_SONGS), now, now, source)
            made = p
            s.copy(playlists = listOf(p) + s.playlists)
        }
        return made
    }

    fun rename(id: String, name: String) = edit(id) { p ->
        val n = cleanName(name)
        if (n.isEmpty()) p else p.copy(name = n)
    }

    fun deletePlaylist(id: String) = change { s -> s.copy(playlists = s.playlists.filter { it.id != id }) }

    /** Adds [songs] at the end of playlist [id] (ones already in it are skipped). How many went in. */
    fun addToPlaylist(id: String, songs: List<Song>): Int {
        var added = 0
        edit(id) { p ->
            val have = p.songs.mapTo(HashSet()) { it.videoId }
            val fresh = songs.map(::clean).distinctBy { it.videoId }.filter { it.videoId !in have }.take(MAX_SONGS - p.songs.size)
            added = fresh.size
            if (fresh.isEmpty()) p else p.copy(songs = p.songs + fresh)
        }
        return added
    }

    fun removeFromPlaylist(id: String, index: Int) = edit(id) { p ->
        if (index !in p.songs.indices) p else p.copy(songs = p.songs.toMutableList().apply { removeAt(index) })
    }

    /** Moves the song at [from] to [to] in playlist [id] (drag to reorder). */
    fun move(id: String, from: Int, to: Int) = edit(id) { p ->
        if (from !in p.songs.indices || from == to) return@edit p
        val l = p.songs.toMutableList()
        val s = l.removeAt(from)
        l.add(to.coerceIn(0, l.size), s)
        p.copy(songs = l)
    }

    /** A song a Jam played: on top of Recently played (once, its latest), the last [MAX_RECENT] kept. */
    fun played(song: Song, by: String = "", byMe: Boolean = true) = change { s ->
        val c = clean(song)
        if (s.recent.firstOrNull()?.song?.videoId == c.videoId) return@change s
        s.copy(recent = (listOf(PlayedSong(c, clock(), by, byMe)) + s.recent.filter { it.song.videoId != c.videoId }).take(MAX_RECENT))
    }

    fun clearRecent() = change { s -> s.copy(recent = emptyList()) }

    /**
     * Imports a YouTube or YouTube Music playlist [source] as a new playlist, every song in it
     * (up to [MAX_SONGS]), through [resolver]. Throws [JamResolveException] with a short reason.
     */
    suspend fun import(source: JamSource.YouTubePlaylist, resolver: JamResolver, progress: (Int) -> Unit = {}): Playlist {
        var count = 0
        val r = resolver.stream(source, MAX_SONGS, onTracks = { batch -> count += batch.size; progress(count) })
        if (r.tracks.isEmpty()) throw JamResolveException("That playlist is empty or private")
        return createPlaylist(r.title, r.tracks.map { Song.of(it) }, source.list)
            ?: throw JamResolveException("You have $MAX_PLAYLISTS playlists. Remove one first.")
    }

    private fun edit(id: String, f: (Playlist) -> Playlist) = change { s ->
        val i = s.playlists.indexOfFirst { it.id == id }
        if (i < 0) return@change s
        val old = s.playlists[i]
        val p = f(old)
        if (p == old) s else s.copy(playlists = s.playlists.toMutableList().apply { set(i, p.copy(updatedAt = clock())) })
    }

    private fun clean(s: Song): Song = s.copy(
        title = s.title.trim().take(100),
        artist = JamKeepGoing.clean(s.artist).trim().take(60),
        durationMs = s.durationMs.coerceAtLeast(0),
        thumbnail = s.thumbnail?.takeIf { it.startsWith("https://") && it.length <= 400 },
    )

    /** Where it's kept. */
    abstract class Store {
        abstract fun read(): MusicLibraryState?
        abstract fun write(state: MusicLibraryState)

        class Memory(private var held: MusicLibraryState? = null) : Store() {
            override fun read() = held
            override fun write(state: MusicLibraryState) {
                held = state
            }
        }

        /** One JSON file, rewritten whole (through a temporary file) on each change. */
        class FileStore(private val file: File) : Store() {
            override fun read(): MusicLibraryState? = if (file.exists()) decode(file.readText()) else null

            override fun write(state: MusicLibraryState) {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(encode(state))
                if (!tmp.renameTo(file)) {
                    file.delete()
                    tmp.renameTo(file)
                }
            }
        }
    }

    companion object {
        const val MAX_SAVED = 5_000
        const val MAX_PLAYLISTS = 200
        const val MAX_SONGS = JamLimits.QUEUE_MAX
        /** Recently played: the last this many songs Jams played. */
        const val MAX_RECENT = 200
        const val NAME_MAX = 60

        fun cleanName(name: String): String = name.replace(Regex("\\s+"), " ").trim().take(NAME_MAX)

        /** [name] (or "Playlist"), with " 2", " 3"... if one of [have] is called that already. */
        fun uniqueName(name: String, have: List<Playlist>): String {
            val base = cleanName(name).ifEmpty { "Playlist" }
            val taken = have.mapTo(HashSet()) { it.name.lowercase() }
            if (base.lowercase() !in taken) return base
            var n = 2
            while ("$base $n".lowercase() in taken) n++
            return "$base $n"
        }

        fun encode(s: MusicLibraryState): String = JSONObject()
            .put("v", 1)
            .put("saved", JSONArray().apply { s.saved.forEach { put(songJson(it)) } })
            .put("playlists", JSONArray().apply {
                s.playlists.forEach { p ->
                    put(
                        JSONObject().put("id", p.id).put("name", p.name).put("created", p.createdAt).put("updated", p.updatedAt)
                            .apply { p.source?.let { put("source", it) } }
                            .put("songs", JSONArray().apply { p.songs.forEach { put(songJson(it)) } }),
                    )
                }
            })
            .put("recent", JSONArray().apply {
                s.recent.forEach { r -> put(songJson(r.song).put("at", r.at).put("by", r.by).put("me", r.byMe)) }
            })
            .toString()

        /** Null if [text] isn't a library at all; entries that don't read are skipped. */
        fun decode(text: String): MusicLibraryState? {
            val o = runCatching { JSONObject(text) }.getOrNull() ?: return null
            fun songs(a: JSONArray?): List<Song> = a?.let { arr -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::songOf) } }.orEmpty()
            val playlists = o.optJSONArray("playlists")?.let { a ->
                (0 until a.length()).mapNotNull { i ->
                    val p = a.optJSONObject(i) ?: return@mapNotNull null
                    val id = p.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    Playlist(
                        id,
                        cleanName(p.optString("name")).ifEmpty { "Playlist" },
                        songs(p.optJSONArray("songs")).take(MAX_SONGS),
                        p.optLong("created"),
                        p.optLong("updated"),
                        p.optString("source").takeIf { it.isNotBlank() },
                    )
                }
            }.orEmpty()
            val recent = o.optJSONArray("recent")?.let { a ->
                (0 until a.length()).mapNotNull { i ->
                    val r = a.optJSONObject(i) ?: return@mapNotNull null
                    PlayedSong(songOf(r) ?: return@mapNotNull null, r.optLong("at"), r.optString("by"), r.optBoolean("me", true))
                }
            }.orEmpty()
            return MusicLibraryState(songs(o.optJSONArray("saved")).take(MAX_SAVED), playlists.take(MAX_PLAYLISTS), recent.take(MAX_RECENT))
        }

        private fun songJson(s: Song) = JSONObject().put("id", s.videoId).put("t", s.title).put("a", s.artist).put("d", s.durationMs)
            .apply { s.thumbnail?.let { put("th", it) } }

        private fun songOf(o: JSONObject): Song? {
            val id = o.optString("id").takeIf(JamLinks::isVideoId) ?: return null
            return Song(id, o.optString("t").take(100), o.optString("a").take(60), o.optLong("d").coerceAtLeast(0), o.optString("th").takeIf { it.startsWith("https://") })
        }
    }
}
