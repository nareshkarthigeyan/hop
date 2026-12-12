package social.hop.jam

import org.json.JSONArray
import org.json.JSONObject
import social.hop.data.model.ChatAppKind
import social.hop.data.model.ChatItem

/** A playlist someone shared into a chat, as its card reads. */
data class PlaylistCard(
    val name: String,
    /** How many songs the playlist has (the card may carry fewer: see [complete]). */
    val count: Int,
    val songs: List<Song>,
    /** The YouTube playlist it came from: the whole of it can be read from there. */
    val source: String? = null,
) {
    /** The card carries every song. */
    val complete: Boolean get() = songs.size >= count

    /** "Road trip · 24 videos". */
    val summary: String get() = "$name · ${songCount(count)}"
}

/**
 * chat lane (#125): a playlist shared into a chat, as a card (kind [KIND]). Its data is
 * `{"v":1,"t": name,"n": song count,"s": [[videoId, title, artist, seconds], ...],"src": YouTube
 * list id}`; as many songs as fit in a card's 4 KB go in, in order, and [PlaylistCard.count] says
 * how many there are. Older apps show the text: the name and count, then a YouTube link that
 * plays the first songs.
 */
object PlaylistCards {
    const val KIND = 35
    /** Room left in a card's data for the songs (the rest is the name and count). */
    private const val BUDGET = ChatAppKind.MAX_DATA - 300
    /** youtube.com plays this many ids from one `watch_videos` link. */
    const val LINK_SONGS = 50

    /** The plain text older apps show (its first line is the card's title in the inbox). */
    fun fallback(me: String, p: Playlist): String {
        val head = "$me shared a playlist: ${p.summary}"
        val link = p.source?.let { "https://music.youtube.com/playlist?list=$it" }
            ?: p.songs.take(LINK_SONGS).takeIf { it.isNotEmpty() }?.joinToString(",", prefix = "https://www.youtube.com/watch_videos?video_ids=") { it.videoId }
        return listOfNotNull(head, link).joinToString("\n")
    }

    fun card(p: Playlist): String {
        val songs = JSONArray()
        var size = 0
        for (s in p.songs) {
            val row = JSONArray().put(s.videoId).put(s.title.take(100)).put(s.artist.take(60)).put(s.durationMs / 1000)
            val bytes = row.toString().toByteArray(Charsets.UTF_8).size + 1
            if (size + bytes > BUDGET) break
            songs.put(row)
            size += bytes
        }
        return JSONObject()
            .put("v", 1)
            .put("t", p.name.take(MusicLibrary.NAME_MAX))
            .put("n", p.songs.size)
            .put("s", songs)
            .apply { p.source?.let { put("src", it) } }
            .toString()
    }

    /** The card's playlist, or null when it doesn't read (its text shows instead). */
    fun read(data: String): PlaylistCard? {
        val o = runCatching { JSONObject(data) }.getOrNull() ?: return null
        val name = MusicLibrary.cleanName(o.optString("t")).ifEmpty { return null }
        val a = o.optJSONArray("s") ?: return null
        val songs = (0 until a.length()).mapNotNull { i ->
            val r = a.optJSONArray(i) ?: return@mapNotNull null
            val id = r.optString(0).takeIf(JamLinks::isVideoId) ?: return@mapNotNull null
            Song(id, r.optString(1).take(100), r.optString(2).take(60), r.optLong(3).coerceIn(0, 24 * 3600) * 1000)
        }.distinctBy { it.videoId }
        val count = o.optInt("n", songs.size).coerceIn(songs.size, MusicLibrary.MAX_SONGS)
        val src = o.optString("src").takeIf { Regex("^[A-Za-z0-9_-]{10,64}$").matches(it) }
        if (songs.isEmpty() && src == null) return null
        return PlaylistCard(name, count, songs, src)
    }

    /** The playlist card on [item]: its author's own card record. */
    fun of(item: ChatItem): PlaylistCard? {
        if (item.appCard != KIND || item.removed) return null
        val rec = item.apps.firstOrNull { it.kind == KIND && it.author == item.author.feed } ?: return null
        return read(rec.data)
    }
}
