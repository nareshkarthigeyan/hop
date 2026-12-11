package social.hop.jam

import java.text.Normalizer
import kotlin.math.abs

/**
 * #116 Continue in Jam: what another app is playing, as its media session tells it.
 * [positionMs] was the position at [updatedAtMs] (this phone's clock); [speed] is the
 * playback speed (1 = normal).
 */
data class NowPlaying(
    val packageName: String,
    /** The app's name, for "Playing in Spotify". */
    val appLabel: String,
    val title: String,
    /** The artist; for a video, its channel. */
    val artist: String,
    /** 0 when the app doesn't say. */
    val durationMs: Long,
    val positionMs: Long,
    val updatedAtMs: Long,
    val speed: Float = 1f,
    val playing: Boolean = true,
) {
    val kind: Kind get() = ContinueMatch.kindOf(packageName)

    /** One song in one app: what "this play" is keyed on, and the match cache's key. */
    val key: String get() = "$packageName\u0000${title.trim()}\u0000${artist.trim()}\u0000${durationMs / 1000}"

    enum class Kind { Song, Video }
}

/**
 * #116: finds the YouTube video that is the song (or video) another app is playing, or nothing.
 * Match first, prompt after: a wrong song is worse than no card, so every rule here says no
 * when unsure.
 *
 * - Title and artist must match once both are normalised (case, accents, punctuation, and
 *   feat./remaster/official/lyrics-style tags taken out).
 * - The length is within [SONG_SLACK_MS] of the source (a video: [VIDEO_SLACK_MS]); a source
 *   that doesn't say its length never matches.
 * - Covers, karaoke, 8D, sped-up, slowed, nightcore, remixes, live and similar versions are
 *   skipped unless the source is one too.
 * - Among matches, an official audio upload ("Artist - Topic") first, then the closest length.
 */
object ContinueMatch {
    const val SONG_SLACK_MS = 2_000L
    const val VIDEO_SLACK_MS = 1_000L
    /** Don't start a song this close to its end: it would be over before anyone joins. */
    const val END_MARGIN_MS = 5_000L

    /** Apps whose media session is a YouTube video (title and channel), not a song. */
    val VIDEO_APPS = setOf(
        "com.google.android.youtube",
        "app.revanced.android.youtube",
        "app.rvx.android.youtube",
        "org.schabi.newpipe",
        "org.polymorphicshade.newpipe",
        "com.github.libretube",
    )

    /** Versions that are not the song unless the source says it is one too. */
    private val VERSIONS = listOf(
        "cover", "karaoke", "8d", "sped up", "speed up", "slowed", "nightcore", "reverb", "remix",
        "live", "instrumental", "acoustic", "bass boosted", "1 hour", "10 hours", "loop", "tutorial",
        "reaction", "piano version", "edit audio", "daycore", "chipmunk", "mashup", "parody",
    )

    /** Words a YouTube title adds around a song's name. */
    private val FILLER = setOf(
        "official", "video", "audio", "music", "lyric", "lyrics", "hd", "hq", "4k", "mv", "visualizer",
        "visualiser", "topic", "feat", "ft", "featuring", "with", "x", "and", "explicit", "clean", "version",
        "remastered", "remaster", "full", "song", "videoclip", "clip", "vevo", "original", "the", "by",
    )

    fun kindOf(pkg: String): NowPlaying.Kind = if (pkg in VIDEO_APPS) NowPlaying.Kind.Video else NowPlaying.Kind.Song

    /** The best match for [np] among [results] (a YouTube search's videos), or null. */
    fun best(np: NowPlaying, results: List<FoundTrack>): FoundTrack? {
        if (np.durationMs <= 0 || np.title.isBlank()) return null
        val ok = results.filter { it.videoId != null && matches(np, it) }
        return ok.minWithOrNull(
            // The artist's own upload ("- Topic", then their channel) before anyone's reupload.
            compareBy<FoundTrack> { if (isTopic(it.artist)) 0 else if (byArtist(np.artist, it.artist)) 1 else 2 }
                .thenBy { abs(it.durationMs - np.durationMs) },
        )
    }

    fun matches(np: NowPlaying, r: FoundTrack): Boolean {
        if (r.durationMs <= 0) return false
        // YouTube shows whole seconds: compare against the source cut the same way.
        val src = np.durationMs / 1000 * 1000
        val slack = if (np.kind == NowPlaying.Kind.Video) VIDEO_SLACK_MS else SONG_SLACK_MS
        if (abs(r.durationMs - src) > slack) return false
        if (otherVersion(np.title, r.title)) return false
        return if (np.kind == NowPlaying.Kind.Video) {
            words(np.title) == words(r.title) && channel(np.artist) == channel(r.artist)
        } else {
            songMatches(np.title, np.artist, r.title, r.artist)
        }
    }

    /** [result] is a cover, a remix, sped up… and [source] isn't. */
    fun otherVersion(source: String, result: String): Boolean {
        val s = " ${plain(source)} "
        val r = " ${plain(result)} "
        return VERSIONS.any { v -> r.contains(" $v ") && !s.contains(" $v ") }
    }

    /**
     * The video's title is the song's name, and the artist is the channel or named in the title;
     * anything else in the title is a featured artist or filler.
     */
    fun songMatches(title: String, artist: String, ytTitle: String, channel: String): Boolean {
        val name = words(title)
        if (name.isEmpty()) return false
        val yt = words(ytTitle)
        val at = indexOf(yt, name) ?: return false
        val artists = artistWords(artist) + featured(title)
        val leftover = yt.subList(0, at) + yt.subList(at + name.size, yt.size)
        if (leftover.any { it !in artists && it !in FILLER }) return false
        val main = words(primaryArtist(artist))
        if (main.isEmpty()) return false
        val inTitle = indexOf(leftover, main) != null
        return byArtist(artist, channel) || inTitle
    }

    /** The channel is the artist's own ("Queen", "Queen Official", "QueenVEVO", "Queen - Topic"). */
    fun byArtist(artist: String, channel: String): Boolean {
        val main = words(primaryArtist(artist))
        if (main.isEmpty()) return false
        val ch = words(channel(channel))
        return ch == main || ch == words(artist) ||
            (ch.size > main.size && indexOf(ch, main) == 0 && ch.drop(main.size).all { it in FILLER })
    }

    /** "Artist - Topic" is YouTube's official audio upload. */
    fun isTopic(channel: String): Boolean = channel.trim().endsWith(" - Topic", ignoreCase = true)

    /** A channel's name without " - Topic" and VEVO. */
    fun channel(c: String): String = c.trim()
        .replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""VEVO$""", RegexOption.IGNORE_CASE), "")
        .let(::plain)

    /** "Queen, David Bowie" → "Queen"; "A & B" → "A"; "A feat. B" → "A". */
    fun primaryArtist(a: String): String =
        a.split(Regex("""\s*(,|&|;|/|\bfeat\.?|\bft\.?|\bfeaturing\b|\bx\b|\band\b)\s*""", RegexOption.IGNORE_CASE))
            .firstOrNull { it.isNotBlank() }.orEmpty()

    private fun artistWords(a: String): Set<String> = words(a).toSet()

    /** The artists a title names after feat./ft./with. */
    private fun featured(title: String): Set<String> {
        val m = Regex("""\b(feat\.?|ft\.?|featuring|with)\s+([^)\]\-]+)""", RegexOption.IGNORE_CASE).findAll(title)
        return m.flatMap { words(it.groupValues[2]) }.toSet()
    }

    /**
     * Lower case, no accents, no tags in brackets that don't change the song (feat., remaster,
     * official video, lyrics…), punctuation to spaces.
     */
    fun normalize(s: String): String {
        var t = s
        // Bracketed tags: (feat. X), [Official Video], (Remastered 2011), (Lyrics)…
        t = t.replace(Regex("""[(\[]([^)\]]*)[)\]]""")) { m ->
            val inner = plain(m.groupValues[1])
            if (TAG_WORDS.any { inner.startsWith(it) || inner.contains(" $it") || inner == it } ) " " else " ${m.groupValues[1]} "
        }
        // " - Remastered 2009", " - 2011 Remaster", " - Single Version" at the end.
        t = t.replace(Regex("""\s+-\s+[^-]*\b(remaster(ed)?|single version|radio edit|mono|stereo|bonus track)\b[^-]*$""", RegexOption.IGNORE_CASE), "")
        return plain(t)
    }

    private val TAG_WORDS = listOf(
        "feat", "ft", "featuring", "with", "remaster", "official", "lyric", "lyrics", "audio", "video", "visualizer",
        "visualiser", "hd", "hq", "4k", "explicit", "clean", "mv", "music video", "from", "prod",
    )

    /** Lower case, accents off, "&" as "and", anything but letters and digits a space. */
    fun plain(s: String): String {
        val n = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("""\p{Mn}+"""), "")
        return n.replace("&", " and ").replace("’", "").replace("'", "")
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim().replace(Regex("""\s+"""), " ")
    }

    fun words(s: String): List<String> = normalize(s).split(' ').filter { it.isNotBlank() }

    private fun indexOf(hay: List<String>, needle: List<String>): Int? {
        if (needle.isEmpty() || needle.size > hay.size) return null
        for (i in 0..hay.size - needle.size) if (hay.subList(i, i + needle.size) == needle) return i
        return null
    }

    /** Where the source is now: its position moved on by the time since it was read, at its speed. */
    fun position(np: NowPlaying, now: Long): Long {
        val moved = if (np.playing) ((now - np.updatedAtMs).coerceAtLeast(0) * np.speed).toLong() else 0L
        return (np.positionMs + moved).coerceAtLeast(0)
    }

    /**
     * Where to start [video] so it lines up with the source now: the same moment, measured from
     * the end when the lengths differ (an intro), never past [END_MARGIN_MS] before its end.
     */
    fun startAt(np: NowPlaying, video: FoundTrack, now: Long): Long {
        val pos = position(np, now)
        val from = if (video.durationMs > 0 && np.durationMs > 0 && abs(video.durationMs - np.durationMs) > 1_000) {
            pos + (video.durationMs - np.durationMs)
        } else pos
        val max = (video.durationMs - END_MARGIN_MS).coerceAtLeast(0)
        return if (video.durationMs > 0) from.coerceIn(0, max) else from.coerceAtLeast(0)
    }

    /** What to search YouTube for. */
    fun query(np: NowPlaying): String = when (np.kind) {
        NowPlaying.Kind.Video -> "${np.title} ${np.artist}".trim()
        NowPlaying.Kind.Song -> "${primaryArtist(np.artist)} ${normalizeQuery(np.title)}".trim()
    }

    private fun normalizeQuery(t: String): String =
        t.replace(Regex("""\s+-\s+[^-]*\b(remaster(ed)?)\b[^-]*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\((feat|ft)\.?[^)]*\)""", RegexOption.IGNORE_CASE), "").trim()
}

/**
 * #116: how often Continue in Jam may ask, per Hop session (from opening the app until it has been
 * in the background for [SESSION_GAP_MS]): the Home card at most once, nothing more after two
 * dismissals, and never again for a play that was already offered.
 */
class ContinueSession(private val clock: () -> Long) {
    private var backgroundSince: Long? = null
    private var shown = false
    private var dismissals = 0
    private val offered = HashSet<String>()

    @Synchronized
    fun foreground() {
        val since = backgroundSince
        backgroundSince = null
        if (since != null && clock() - since >= SESSION_GAP_MS) {
            shown = false
            dismissals = 0
            offered.clear()
        }
    }

    @Synchronized
    fun background() {
        if (backgroundSince == null) backgroundSince = clock()
    }

    /** May the Home card offer [key] (a [NowPlaying.key]) now? */
    @Synchronized
    fun mayOffer(key: String): Boolean = !shown && dismissals < MAX_DISMISSALS && key !in offered

    @Synchronized
    fun shown(key: String) {
        shown = true
        offered += key
    }

    @Synchronized
    fun dismissed() {
        dismissals++
    }

    companion object {
        const val SESSION_GAP_MS = 30 * 60 * 1000L
        const val MAX_DISMISSALS = 2
    }
}
