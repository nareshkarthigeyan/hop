package social.hop.jam

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import social.hop.data.HopBackend
import social.hop.data.model.Jam
import social.hop.data.model.JamCommand
import social.hop.data.model.JamControl
import social.hop.data.model.JamTrackInput
import social.hop.data.model.LiveJam

/**
 * #116 Continue in Jam: what another app is playing ([NowPlaying]), already matched to the
 * YouTube video that plays it ([video]), and the Jam to take it to: mine ([Target.Mine]), one I
 * can join ([Target.Join]) or a new one ([Target.Start]).
 */
data class ContinueOffer(val playing: NowPlaying, val video: FoundTrack, val target: Target) {
    sealed interface Target {
        data object Start : Target
        /** I'm in a Jam: add it there. */
        data class Mine(val canControl: Boolean) : Target
        /** A friend's or a chat's Jam is on that I can join. */
        data class Join(val jam: LiveJam) : Target
    }

    companion object {
        /** Where it goes: my Jam first, then one on that I can join, else a new one. */
        fun target(mine: Jam?, live: List<LiveJam>, me: String?): Target = when {
            mine != null -> Target.Mine(mine.canControl)
            else -> live.firstOrNull { it.host.feed != me }?.let { Target.Join(it) } ?: Target.Start
        }
    }
}

/** The card's words (unit-tested): short and plain, no exclamation marks. */
object ContinueCopy {
    /**
     * The card's first line in three parts, the middle one bold: "Noticed you're playing **Get
     * Lucky**", or "**Easy's** Jam is on". The song comes last so it's what gets cut short.
     */
    fun headline(o: ContinueOffer): Triple<String, String, String> = when (val t = o.target) {
        is ContinueOffer.Target.Join -> Triple("", "${host(t)}'s", " Jam is on")
        else -> Triple("Noticed you're playing ", o.playing.title, "")
    }

    /** The second line: the question. */
    fun nudge(o: ContinueOffer): String = when (o.target) {
        ContinueOffer.Target.Start -> "Keep it going on Hop with friends?"
        is ContinueOffer.Target.Join -> "Add ${short(o.playing.title)} and join?"
        is ContinueOffer.Target.Mine -> "Add it to your Jam?"
    }

    /** The one button on the card. */
    fun primary(o: ContinueOffer): String = when (o.target) {
        ContinueOffer.Target.Start -> "Jam it"
        is ContinueOffer.Target.Join -> "Join"
        is ContinueOffer.Target.Mine -> "Add"
    }

    /** "Bohemian Rhapsody - Remastered 2011 (Live…)" → "Bohemian Rhapsody", for inside a sentence. */
    fun short(title: String): String {
        val t = title.substringBefore(" (").substringBefore(" [").substringBefore(" - ").trim().ifEmpty { title.trim() }
        return if (t.length > SHORT_MAX) t.take(SHORT_MAX - 1).trimEnd() + "…" else t
    }

    private fun host(t: ContinueOffer.Target.Join) = t.jam.host.name.substringBefore(' ')

    /** Under the song in the sheet: who sings it. */
    fun artist(o: ContinueOffer): String = o.playing.artist.ifBlank { o.video.artist }

    /** What will play, so what you see is what plays. */
    fun source(o: ContinueOffer): String {
        val len = if (o.video.durationMs > 0) " · ${clock(o.video.durationMs)}" else ""
        return "From ${o.playing.appLabel} · plays from YouTube$len"
    }

    /** The whole card in one sentence, for TalkBack. */
    fun spoken(o: ContinueOffer): String = headline(o).let { (a, b, c) -> "$a$b$c. ${nudge(o)}" }

    fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    const val SHORT_MAX = 28
    const val START_WITH_SONG = "Start a Jam with this song"
    const val START_EMPTY = "Start an empty Jam"
    const val JOIN_ADD = "Join and add to queue"
    const val JOIN_PLAY = "Join and play now"
    const val JUST_JOIN = "Just join"
    const val ADD = "Add to queue"
    const val PLAY_NOW = "Play now"
    const val NOT_NOW = "Not now"
}

/**
 * #116: watches for another app playing when Hop comes to the front, matches the song first and
 * only then offers it ([offer]). No confident match: no card. At most once per Hop session (see
 * [ContinueSession]), never for Hop's own sessions, and only with the setting on and
 * Notification access granted.
 */
class ContinueJam(
    private val jam: JamManager,
    private val backend: HopBackend,
    internal val source: NowPlayingSource,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    /** "Offer to Jam what I'm playing" (Settings). */
    private val enabled: suspend () -> Boolean = { true },
    /** A YouTube search's videos, in order; null when YouTube couldn't be reached. */
    private val search: suspend (String) -> List<FoundTrack>? = defaultSearch(),
    /** Jams on that I could join (Discover's list). */
    private val liveJams: suspend () -> List<LiveJam> = { LiveJams.read(backend, clock()) },
    /** Where the media sessions are read and paused. */
    private val io: kotlin.coroutines.CoroutineContext = Dispatchers.IO,
) {
    private val _offer = MutableStateFlow<ContinueOffer?>(null)
    val offer: StateFlow<ContinueOffer?> = _offer.asStateFlow()

    val session = ContinueSession(clock)
    private val matches = object : LinkedHashMap<String, FoundTrack?>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FoundTrack?>) = size > MATCH_CACHE
    }
    private var checking: Job? = null

    fun foreground() {
        session.foreground()
    }

    fun background() {
        session.background()
    }

    /** Hop's Home is in front: look at what's playing (and drop a card whose song has moved on). */
    fun check() {
        if (checking?.isActive == true) return
        checking = scope.launch { runCatching { look() } }
    }

    private suspend fun look() {
        val now = withContext(io) { source.current() }
        val shown = _offer.value
        if (shown != null) {
            // The song changed or stopped: the card goes (and doesn't come back this session).
            if (now?.key != shown.playing.key || !now.playing) _offer.value = null
            return
        }
        if (now == null || !now.playing) return
        if (!enabled() || !source.hasAccess() || !session.mayOffer(now.key)) {
            log("not offering: enabled=${enabled()} access=${source.hasAccess()} session=${session.mayOffer(now.key)}")
            return
        }
        val video = match(now) ?: return log("no confident match for ${now.key}")
        // Still the same song once matched?
        val still = withContext(io) { source.current() }
        if (still?.key != now.key || !still.playing) return log("the song moved on while matching")
        if (!session.mayOffer(now.key)) return
        val live = if (jam.jam.value == null) runCatching { liveJams() }.getOrDefault(emptyList()) else emptyList()
        val me = runCatching { backend.me().feed }.getOrNull()
        _offer.value = ContinueOffer(still, video, ContinueOffer.target(jam.jam.value, live, me))
        session.shown(now.key)
    }

    /** The cached match for [np], else a lookup. A failed lookup isn't remembered; no match is. */
    private suspend fun match(np: NowPlaying): FoundTrack? {
        synchronized(matches) { if (matches.containsKey(np.key)) return matches[np.key] }
        val results = search(ContinueMatch.query(np)) ?: return null.also { log("search failed") }
        log("${results.size} results for ${ContinueMatch.query(np)}")
        val best = ContinueMatch.best(np, results)
        synchronized(matches) { matches[np.key] = best }
        return best
    }

    private fun log(m: String) {
        if (social.hop.BuildConfig.DEBUG) runCatching { android.util.Log.d("HopContinue", m) }
    }

    fun dismiss() {
        if (_offer.value == null) return
        _offer.value = null
        session.dismissed()
    }

    /** "Start a Jam with this song": a personal Jam playing it from where the other app is. */
    fun startWithSong() = act { o ->
        jam.startPersonal("Jam", friendsCanJoin = true)
        val j = awaitJam { it != null } ?: return@act fail()
        play(o, j)
    }

    /** "Start an empty Jam". */
    fun startEmpty() = act { jam.startPersonal("Jam", friendsCanJoin = true) }

    /** "Just join". */
    fun justJoin() = act { o -> joinTarget(o) }

    /** "Join and add to queue". */
    fun joinAndAdd() = act { o ->
        val j = joinTarget(o) ?: return@act fail()
        add(o, j, playNext = false)
        jam.messages.tryEmit("Added to the queue")
    }

    /** "Join and play now" (offered only when I may control; otherwise it queues and says why). */
    fun joinAndPlay() = act { o ->
        val j = joinTarget(o) ?: return@act fail()
        if (j.canControl) play(o, j) else {
            add(o, j, playNext = false)
            jam.messages.tryEmit("Added to the queue. ${JamControl.hint(j)}")
        }
    }

    /** In my Jam already: "Add to queue". */
    fun addToMine() = act { o ->
        val j = jam.jam.value ?: return@act fail()
        add(o, j, playNext = false)
        jam.messages.tryEmit("Added to the queue")
    }

    /** In my Jam already: "Play now". */
    fun playInMine() = act { o ->
        val j = jam.jam.value ?: return@act fail()
        if (j.canControl) play(o, j) else {
            add(o, j, playNext = false)
            jam.messages.tryEmit("Added to the queue. ${JamControl.hint(j)}")
        }
    }

    private fun act(block: suspend (ContinueOffer) -> Unit) {
        val o = _offer.value ?: return
        _offer.value = null
        scope.launch {
            runCatching { block(o) }.onFailure { jam.messages.tryEmit("Couldn't bring that song in") }
        }
    }

    private fun fail() {
        jam.messages.tryEmit("Couldn't bring that song in")
    }

    private suspend fun joinTarget(o: ContinueOffer): Jam? {
        val t = o.target as? ContinueOffer.Target.Join ?: return null
        jam.join(t.jam.chatId, t.jam.inviteId)
        return awaitJam { it?.room == t.jam.id }
    }

    private suspend fun awaitJam(ok: (Jam?) -> Boolean): Jam? =
        withTimeoutOrNull(JOIN_WAIT_MS) { jam.jam.first { ok(it) } }

    private fun input(o: ContinueOffer) =
        JamTrackInput(o.video.videoId!!, o.playing.title.take(100), o.playing.artist.take(60), o.video.durationMs)

    private suspend fun add(o: ContinueOffer, j: Jam, playNext: Boolean) {
        backend.jamCommand(JamCommand.Add(listOf(input(o)), playNext = playNext && j.canControl))
    }

    /**
     * Puts the song on now, at the moment the other app is at, then pauses that app so it
     * doesn't play twice.
     */
    private suspend fun play(o: ContinueOffer, j: Jam) {
        val id = o.video.videoId!!
        val before = j.queue.map { it.id }.toSet()
        backend.jamCommand(JamCommand.Add(listOf(input(o)), playNext = true))
        val added = withTimeoutOrNull(JOIN_WAIT_MS) {
            jam.jam.first { cur -> cur?.queue?.any { it.videoId == id && it.id !in before } == true }
        }?.let { cur -> cur to cur.queue.last { it.videoId == id && it.id !in before } } ?: return
        val (cur, track) = added
        if (cur.current != track.id) {
            JamQueueHistory.playNow(cur, track.id).forEach { backend.jamCommand(it) }
            withTimeoutOrNull(SETTLE_MS) { jam.jam.first { it?.current == track.id } }
        }
        backend.jamCommand(JamCommand.Seek(ContinueMatch.startAt(o.playing, o.video, clock())))
        if (jam.jam.value?.playing != true) backend.jamCommand(JamCommand.Play)
        withContext(io) { source.pause(o.playing.packageName) }
    }

    companion object {
        const val MATCH_CACHE = 64
        const val JOIN_WAIT_MS = 45_000L
        const val SETTLE_MS = 5_000L

        /**
         * Follows the app to the front and back (a session ends after 30 minutes away). Debug
         * builds also take a fake session over adb ([DebugNowPlaying]).
         */
        fun watch(context: android.content.Context?, c: ContinueJam) {
            if (context == null) return
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                    override fun onStart(owner: androidx.lifecycle.LifecycleOwner) = c.foreground()
                    override fun onStop(owner: androidx.lifecycle.LifecycleOwner) = c.background()
                })
                val src = c.source as? AndroidNowPlaying
                if (social.hop.BuildConfig.DEBUG && src != null) DebugNowPlaying.register(context, src) { c.check() }
            }
        }

        /** YouTube's search page through Hop's guarded fetcher (the Jam resolver's own). */
        fun defaultSearch(): suspend (String) -> List<FoundTrack>? {
            val fetch = JamResolver.defaultFetch(social.hop.links.SafeFetcher())
            return { q ->
                withContext(Dispatchers.IO) {
                    val html = fetch(JamLinks.searchUrl(q))
                    if (social.hop.BuildConfig.DEBUG) runCatching {
                        android.util.Log.d("HopContinue", "page ${html?.length} initialData=${html?.indexOf("ytInitialData")} head=${html?.take(300)?.replace('\n', ' ')}")
                    }
                    html?.let(JamParsers::youtubeSearch)
                }
            }
        }
    }
}
