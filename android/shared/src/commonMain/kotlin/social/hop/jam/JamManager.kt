package social.hop.jam

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.data.HopBackend
import social.hop.data.model.ChatItem
import social.hop.data.model.HopEvent
import social.hop.data.model.Jam
import social.hop.data.model.JamChatLine
import social.hop.data.model.JamCommand
import social.hop.data.model.JamControl
import social.hop.data.model.JamControlMode
import social.hop.data.model.JamLimits
import social.hop.data.model.JamTrack
import social.hop.data.model.JamTrackInput
import social.hop.data.model.Profile
import social.hop.ui.common.friendly

/** The drawers of the full player, and the tabs of the peek bar under it. */
enum class JamPanel { Queue, Chat, People }

/** How the Jam screen shows the player: the video, or a record sleeve for music. */
enum class JamMode { Video, Music }

/** An invitation that just arrived while the app is open: a banner offers to join. */
data class JamRinging(val chat: String, val messageId: String, val from: Profile, val title: String)

/**
 * A playlist or album being added in the background: the queue shows it while it runs, and
 * after, if something is worth saying (songs not found, a note).
 */
data class JamImport(
    val title: String = "",
    /** Tracks sent to the Jam so far. */
    val added: Int = 0,
    /** Tracks looked up so far, of [total] (0 while unknown, as when paging a YouTube playlist). */
    val done: Int = 0,
    val total: Int = 0,
    val unmatched: List<FoundTrack> = emptyList(),
    val note: String? = null,
    val error: String? = null,
    val finished: Boolean = false,
) {
    /** The card's main line. */
    val line: String
        get() = when {
            error != null -> error
            !finished && total > 0 -> "Adding ${done.coerceAtMost(total)} of $total"
            !finished && added > 0 -> "Adding · $added so far"
            !finished -> "Looking it up…"
            title.isNotBlank() -> "Added $added from “$title”"
            else -> "Added $added"
        }

    /** Worth keeping on screen once finished (otherwise a snackbar says it). */
    val worthShowing: Boolean get() = error != null || unmatched.isNotEmpty() || note != null
}

/**
 * The latest queue change that can still be taken back: one swiped-away song, or a Clear (its
 * songs). Like BitChord's queue undo it is latest-only: a newer one replaces it on screen, and
 * the older change goes ahead. The change reaches the host after [JamManager.UNDO_MS].
 */
data class JamUndo(val tracks: List<JamTrack>, val cleared: Boolean = false) {
    constructor(track: JamTrack) : this(listOf(track))

    val track: JamTrack get() = tracks.first()

    /** What the undo bar says. */
    val text: String
        get() = if (cleared) "Cleared ${tracks.size} ${if (tracks.size == 1) "song" else "songs"}" else "Removed “${track.title}”"
}

/** A Jam that just ended for me, whose chat I may save into its conversation. */
data class JamEndedSession(
    val chat: String,
    val title: String,
    val startedAt: Long,
    val endedAt: Long,
    val lines: List<JamChatLine>,
    val reason: String,
    /** Songs in its queue when it ended. */
    val songs: Int = 0,
)

/**
 * The one Jam this phone is in, app-wide: what the Jam screen, the mini-player, the chat cards
 * and the notifications show. Commands go to the core (the host decides); the state comes back
 * as events. The chat lives only here and in the core, unless saved when leaving.
 */
class JamManager(
    private val backend: HopBackend,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    val logs: JamLogStore = JamLogStore.Memory(),
    private val resolver: JamResolver = JamResolver(),
    /** Looks up songs' tempo for the head-bob; null: never (tests, no network). */
    private val tempoSource: JamTempo? = null,
) {
    private val _jam = MutableStateFlow<Jam?>(null)
    val jam: StateFlow<Jam?> = _jam.asStateFlow()

    private val _lines = MutableStateFlow<List<JamChatLine>>(emptyList())
    val lines: StateFlow<List<JamChatLine>> = _lines.asStateFlow()

    private val _friends = MutableStateFlow<List<social.hop.data.model.FriendJam>>(emptyList())
    /** #92: my friends' personal Jams going on now, most recently active first. */
    val friends: StateFlow<List<social.hop.data.model.FriendJam>> = _friends.asStateFlow()

    /** #92: "Show my Jams to friends" (Settings); read when a personal Jam starts. */
    var showToFriends: suspend () -> Boolean = { true }

    /** Re-reads [friends] (on events, and while something shows them: a quiet Jam drops off). */
    fun refreshFriends() {
        if (friendsPreview) return
        scope.launch {
            runCatching { backend.friendsJams() }.onSuccess { if (!friendsPreview) _friends.value = it }
        }
    }

    private var friendsPreview = false

    /** False in screenshots: what's shown is fixed, nothing polls. */
    val friendsLive: Boolean get() = !friendsPreview

    /** Screenshots and previews: friends' Jams as given (and kept: nothing re-reads them). */
    @androidx.annotation.VisibleForTesting
    internal fun previewFriends(list: List<social.hop.data.model.FriendJam>) {
        friendsPreview = true
        _friends.value = list
    }

    /** Screenshots and previews: show [jam] and [lines] as they are, with nothing sent or heard. */
    @androidx.annotation.VisibleForTesting
    internal fun preview(jam: Jam?, lines: List<JamChatLine> = emptyList()) {
        _jam.value = jam
        _lines.value = lines
    }

    /** The "Leave Jam?" sheet is up. */
    val leaveAsk = MutableStateFlow(false)

    /** The Jam screen is open (otherwise the mini-player shows). */
    val expanded = MutableStateFlow(false)
    val mode = MutableStateFlow(JamMode.Video)

    /**
     * The player's layout, kept for the session so reopening it finds it as it was; a new Jam
     * opens split ([playerFull] false: the player on top, Up next and Chat under it). [peekTab]:
     * the lower area's tab.
     */
    val peekTab = MutableStateFlow(JamPanel.Queue)
    val playerFull = MutableStateFlow(false)

    /** How many of [lines] I've seen with the chat open (the rest light the Chat tab's dot). */
    val chatSeen = MutableStateFlow(0)

    private fun resetPanels() {
        peekTab.value = JamPanel.Queue
        playerFull.value = false
        chatSeen.value = 0
    }

    /** Zen: the Jam screen shows only the player, big, with its controls. */
    val zen = MutableStateFlow(false)

    /** Full screen: the video alone, sideways, the system bars hidden (video mode only). */
    val fullscreen = MutableStateFlow(false)

    /** A start or join in progress: the chat it is for. */
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()

    val ringing = MutableStateFlow<JamRinging?>(null)

    /** Set when a Jam ends with something said: the "Save chat?" prompt. */
    val ended = MutableStateFlow<JamEndedSession?>(null)

    /** One-line messages for the snackbar. */
    val messages = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 8)

    private val _import = MutableStateFlow<JamImport?>(null)
    /** The playlist being added in the background, or the outcome of the last one. */
    val import: StateFlow<JamImport?> = _import.asStateFlow()
    private var importJob: Job? = null

    private val _removing = MutableStateFlow<Set<Int>>(emptySet())
    /** Tracks swiped away whose removal waits for its undo time: hidden from the queue. */
    val removing: StateFlow<Set<Int>> = _removing.asStateFlow()
    private val _undo = MutableStateFlow<JamUndo?>(null)
    /** The latest swipe-away, while it can be undone. */
    val undo: StateFlow<JamUndo?> = _undo.asStateFlow()
    private val removals = HashMap<Int, Job>()

    private var startedAt = 0L
    private var ringJob: Job? = null

    private val _tempo = MutableStateFlow<Int?>(null)
    /** The playing song's tempo (beats a minute) while I'm in a Jam, once known; null otherwise. */
    val tempo: StateFlow<Int?> = _tempo.asStateFlow()

    fun start() {
        scope.launch {
            backend.events.collect { e ->
                when (e) {
                    is HopEvent.JamChanged -> onChanged(e.jam)
                    is HopEvent.JamChat -> heard(e.line)
                    is HopEvent.JamAction -> _jam.value?.let { j ->
                        if (e.action.kind.startsWith("keep_going")) viaRoom = j.room to viaRoomIn(j.room) + e.action.by.feed
                        note(JamActivity.of(e.action))
                    }
                    // Only the room shown: the end of one left earlier can arrive after the next began.
                    is HopEvent.JamEnded -> { if (e.room == _jam.value?.room) onEnded(e.chat, e.reason); refreshFriends() }
                    is HopEvent.FriendsJamsChanged -> refreshFriends()
                    is HopEvent.JamInvited -> ring(JamRinging(e.chat, e.messageId, e.from, e.title))
                    else -> Unit
                }
            }
        }
        // The head-bob's tempo: looked up for the playing song only, and only while I'm in the Jam.
        tempoSource?.let { source ->
            scope.launch {
                _jam.map { j -> j?.currentTrack?.let { Triple(it.videoId, it.title, it.artist) } }
                    .distinctUntilChanged()
                    .collectLatest { t ->
                        _tempo.value = null
                        if (t != null) _tempo.value = source.bpm(t.first, t.second, t.third)
                    }
            }
        }
        refreshFriends()
        // Back from a restart of the UI (the core keeps the room).
        scope.launch {
            runCatching { backend.jamCurrent() }.getOrNull()?.let { j ->
                onChanged(j)
                setLines(runCatching { backend.jamChatLog() }.getOrDefault(emptyList()))
            }
        }
    }

    /**
     * A line said in the room. A Keep it going switch line is for 0.9.1 phones (the switch is the
     * room's, [Jam.keepGoing]) and isn't shown; one from a 0.9.1 phone is put into the room by its
     * acting phone ([JamKeepGoing.fold]).
     */
    private fun heard(line: JamChatLine) {
        val on = JamKeepGoing.switchOf(line.text)
        if (on == null) {
            _lines.update { l -> if (l.any { it.id == line.id }) l else (l + line).takeLast(LINES_KEPT) }
            return
        }
        val j = _jam.value ?: return
        if (JamKeepGoing.fold(j, line, on, viaRoomIn(j.room))) scope.launch { runCatching { backend.jamCommand(JamCommand.SetKeepGoing(on)) } }
    }

    /** Who switched Keep it going through a room (this app's way), as the core said: the room, their feeds. */
    private var viaRoom: Pair<String, Set<social.hop.data.model.FeedId>> = "" to emptySet()

    private fun viaRoomIn(room: String): Set<social.hop.data.model.FeedId> = viaRoom.takeIf { it.first == room }?.second.orEmpty()

    /** The room's chat as the core keeps it (joining, or back after a restart). */
    private fun setLines(lines: List<JamChatLine>) {
        _lines.value = lines.filter { JamKeepGoing.switchOf(it.text) == null }
    }

    /**
     * #125: turns "Keep it going" on or off for the room (needs control), and says so in its chat
     * for 0.9.1 phones, which go by that line.
     */
    fun setKeepGoing(on: Boolean) {
        val j = _jam.value ?: return
        if (!j.canControl) {
            messages.tryEmit(JamControl.hint(j))
            return
        }
        if (j.keepGoing == on) return
        scope.launch {
            runCatching { backend.jamCommand(JamCommand.SetKeepGoing(on)) }
                .onSuccess { runCatching { backend.jamChat(JamKeepGoing.line(on)) } }
                .onFailure { failed(it) }
        }
    }

    /**
     * Adds [tracks] for the person pressing (the add sheet's picks, a playlist's "Add all"):
     * at the end, or with [next] right after the current song (needs control).
     */
    fun add(tracks: List<JamTrackInput>, next: Boolean = false) {
        if (tracks.isEmpty() || _jam.value == null) return
        val j = _jam.value!!
        val playNext = next && j.allows(JamCommand.Add(tracks, true))
        scope.launch {
            runCatching { addTracks(tracks.take(JamLimits.QUEUE_MAX - j.queue.size), playNext) }
                .onSuccess { if (tracks.size > 1) messages.tryEmit("Added ${songCount(tracks.size)}") }
                .onFailure { failed(it) }
        }
    }

    /** #125: Keep it going's songs, marked as suggestions, at the end of the queue. */
    internal suspend fun addSuggested(tracks: List<JamTrackInput>) {
        if (tracks.isEmpty()) return
        runCatching { addTracks(tracks.map(JamKeepGoing::mark), next = false) }
    }

    private fun onChanged(j: Jam) {
        val was = _jam.value
        // A state older than what is shown (events can race a command's reply) is dropped.
        if (was != null && was.room == j.room && j.rev < was.rev && j.connected == was.connected && j.members == was.members) return
        if (was == null || was.room != j.room) {
            startedAt = clock()
            resetPanels()
        }
        _jam.value = j
        if (was != null) JamActivity.diff(was, j).forEach(::note)
    }

    /** True while the Jam's chat is on screen: what others do shows there, not as a toast. */
    val chatOpen = MutableStateFlow(false)
    private var lastNote: Pair<Long, JamActivity.Entry>? = null
    private var pendingToast: JamActivity.Entry? = null
    private var toastJob: kotlinx.coroutines.Job? = null
    private var nextSystemId = -1L

    /** Writes who did what into the chat (a burst of adds stays one line) and toasts what others do. */
    private fun note(e: JamActivity.Entry) {
        val now = clock()
        val prev = lastNote?.takeIf { now - it.first < COALESCE_MS }
        val merged = prev?.let { JamActivity.merge(it.second, e) }
        if (merged != null) {
            lastNote = now to merged
            _lines.update { l -> l.map { if (it.id == prevLineId) it.copy(text = merged.text, ts = now) else it } }
        } else {
            lastNote = now to e
            prevLineId = nextSystemId--
            val line = JamChatLine(prevLineId, e.by, e.fromMe, e.text, now, system = true)
            _lines.update { l -> (l + line).takeLast(LINES_KEPT) }
        }
        val shown = merged ?: e
        if (!JamActivity.toasts(shown) || (expanded.value && chatOpen.value)) return
        pendingToast = shown
        toastJob?.cancel()
        toastJob = scope.launch {
            delay(TOAST_SETTLE_MS)
            pendingToast?.let { messages.tryEmit(it.text) }
            pendingToast = null
        }
    }
    private var prevLineId = 0L

    private fun onEnded(chat: String, reason: String) {
        val j = _jam.value ?: return
        val lines = _lines.value
        _jam.value = null
        _lines.value = emptyList()
        importJob?.cancel()
        _import.value = null
        removals.values.forEach { it.cancel() }
        removals.clear()
        _removing.value = emptySet()
        _undo.value = null
        resetPanels()
        expanded.value = false
        zen.value = false
        fullscreen.value = false
        when (reason) {
            "ended" -> if (!j.amHost) messages.tryEmit("${j.host.name} ended the Jam")
            "lost" -> messages.tryEmit("Lost the Jam: nobody could be reached")
            "gone" -> messages.tryEmit("You're not in this Jam any more. Join it again from the chat")
        }
        val said = lines.filter { !it.system }
        if (said.isNotEmpty() && chat.isNotEmpty()) ended.value = JamEndedSession(chat, j.title, startedAt, clock(), said, reason, songs = j.queue.size)
    }

    private fun ring(r: JamRinging) {
        if (_jam.value != null) return
        ringing.value = r
        ringJob?.cancel()
        ringJob = scope.launch {
            delay(RING_MS)
            if (ringing.value == r) ringing.value = null
        }
    }

    /**
     * Starts a Jam in [chat] (hosted here) and opens it; [chat] "" starts a personal Jam (#92).
     * [tracks] (#125, "Start with a playlist") go in at once, and the first one plays.
     */
    fun startJam(chat: String, title: String, tracks: List<JamTrackInput> = emptyList()) {
        if (chat.isEmpty()) return startPersonal(title, friendsCanJoin = true, tracks = tracks)
        startChatJam(chat, title, tracks)
    }

    private fun startChatJam(chat: String, title: String, tracks: List<JamTrackInput>) = launchBusy(chat) {
        val j = backend.jamStart(chat, title)
        onChanged(j)
        _lines.value = emptyList()
        expanded.value = true
        startWith(tracks)
    }

    /** A new Jam's first songs (a playlist it started with), in the background. */
    private fun startWith(tracks: List<JamTrackInput>) {
        if (tracks.isEmpty()) return
        scope.launch {
            runCatching { addTracks(tracks.take(JamLimits.QUEUE_MAX), next = false) }
                .onFailure { failed(it) }
        }
    }

    /**
     * #92: starts a personal Jam (not tied to a chat) and opens it. My friends see it unless
     * "Show my Jams to friends" is off; with [friendsCanJoin] they can join.
     */
    fun startPersonal(title: String, friendsCanJoin: Boolean, tracks: List<JamTrackInput> = emptyList()) = launchBusy(PERSONAL) {
        val j = backend.jamStartPersonal(title, friendsCanJoin, showToFriends())
        onChanged(j)
        _lines.value = emptyList()
        expanded.value = true
        startWith(tracks)
        refreshFriends() // 0.9.1: my own shows with friends' ones
    }

    /** #92: joins [host]'s personal Jam (or opens it, if I'm in it already). */
    fun joinFriend(host: String) {
        val current = _jam.value
        val theirs = _friends.value.firstOrNull { it.host.feed == host }
        if (current != null) {
            if (theirs != null && current.room == theirs.room) expanded.value = true else messages.tryEmit("Leave your Jam first")
            return
        }
        launchBusy(friendKey(host)) {
            val j = backend.jamJoinFriend(host)
            onChanged(j)
            setLines(runCatching { backend.jamChatLog() }.getOrDefault(emptyList()))
            expanded.value = true
            refreshFriends()
        }
    }

    /** Each open chat's live Jam invite, as its thread shows it (for the start button). */
    val activeInChat = MutableStateFlow<Map<String, ChatItem>>(emptyMap())

    fun noteActive(chat: String, item: ChatItem?) = activeInChat.update { if (item == null) it - chat else it + (chat to item) }

    /** A chat has one Jam: starting where one is on joins it (or, if it's over, starts anew). */
    fun startOrJoin(chat: String, title: String, active: ChatItem?, tracks: List<JamTrackInput> = emptyList()) {
        if (active == null) return startJam(chat, title, tracks)
        ringing.value = null
        launchBusy(chat) {
            val joined = try {
                backend.jamJoin(chat, active.id)
            } catch (e: social.hop.data.model.HopException) {
                if (!JamChats.startInstead(e.message.orEmpty(), active.fromMe)) throw e
                null
            }
            if (joined != null) {
                onChanged(joined)
                setLines(runCatching { backend.jamChatLog() }.getOrDefault(emptyList()))
            } else {
                onChanged(backend.jamStart(chat, title))
                _lines.value = emptyList()
            }
            expanded.value = true
            startWith(tracks)
        }
    }

    /**
     * Joins the Jam of the invite [messageId] in [chat] and opens it. [chat] "" joins a friend's
     * personal Jam: [messageId] is then its host's feed ([social.hop.data.model.LiveJam.inviteId]).
     */
    fun join(chat: String, messageId: String) {
        if (chat.isEmpty()) return joinFriend(messageId)
        ringing.value = null
        val current = _jam.value
        if (current != null) {
            if (current.chat == chat) expanded.value = true else messages.tryEmit("Leave your Jam first")
            return
        }
        launchBusy(chat) {
            val j = backend.jamJoin(chat, messageId)
            onChanged(j)
            setLines(runCatching { backend.jamChatLog() }.getOrDefault(emptyList()))
            expanded.value = true
        }
    }

    fun invite(chat: String) = scope.launch {
        runCatching { backend.jamInvite(chat) }
            .onSuccess { messages.tryEmit("Invite sent") }
            .onFailure { failed(it) }
    }

    /** #130: the Invite sheet's sends, and the Jam's link. */
    val invites = JamInviter(backend, scope, jam) { messages.tryEmit(it) }

    /**
     * #130: joins through a Jam link and opens it. The core asks whoever shared it (adding them as
     * a friend when we aren't), which can take up to about a minute. Throws what went wrong.
     */
    suspend fun joinLink(code: String) {
        if (_busy.value != null) throw social.hop.data.model.HopException.Invalid("joining another Jam. Try again in a moment")
        _busy.value = LINK
        try {
            val j = backend.jamJoinLink(code)
            onChanged(j)
            setLines(runCatching { backend.jamChatLog() }.getOrDefault(emptyList()))
            expanded.value = true
            refreshFriends()
        } finally {
            _busy.value = null
        }
    }

    fun command(c: JamCommand) {
        val now = _jam.value
        // The host would ignore it: say why instead (the controls are disabled, so this is rare).
        if (now != null && !now.allows(c)) {
            messages.tryEmit(JamControl.hint(now))
            return
        }
        // Optimistic for the person pressing: the host's state replaces it a moment later. If the
        // command fails, the room didn't change: what it showed comes back (unless newer came).
        val guess = if (c == JamCommand.Pause || c == JamCommand.Play) {
            _jam.value?.let { j ->
                val now = clock()
                val pos = JamClock.expected(j.positionMs, j.atMs, j.playing, now, j.currentTrack?.durationMs ?: 0)
                j to j.copy(playing = c == JamCommand.Play && j.current != null, positionMs = pos, atMs = now).also { _jam.value = it }
            }
        } else {
            null
        }
        scope.launch {
            runCatching { backend.jamCommand(c) }.onFailure {
                guess?.let { (was, shown) -> _jam.compareAndSet(shown, was) }
                failed(it)
            }
        }
    }

    /**
     * Where every room action that failed ends: if the room is gone the player closes and says
     * so ([closeIfGone]); otherwise [say] (the snackbar) tells why. Nothing for a cancelled one.
     */
    private suspend fun failed(e: Throwable, say: (String) -> Unit = { messages.tryEmit(it) }) {
        if (e is kotlinx.coroutines.CancellationException) return
        if (!closeIfGone()) say(e.friendly())
    }

    /**
     * After something failed: if the core isn't in the room this screen shows (the network
     * dropped it under us), close the player and say so, rather than keep a Jam that can't be
     * played. True if it did.
     */
    private suspend fun closeIfGone(): Boolean {
        val j = _jam.value ?: return false
        val current = runCatching { backend.jamCurrent() }.getOrElse { return false }
        if (current?.room == j.room) return false
        if (_jam.value?.room == j.room) onEnded(j.chat, "gone")
        refreshFriends()
        return true
    }

    /**
     * Adds a playlist or album ([source]) in the background: songs go in as they're found (with
     * [playNext], all at once when everything is found, so they stay in order right after the
     * current song). One at a time; it carries on while the Jam screen is closed.
     */
    fun import(source: JamSource, playNext: Boolean): Boolean {
        if (importJob?.isActive == true) {
            messages.tryEmit("Still adding ${_import.value?.title?.takeIf { it.isNotBlank() }?.let { "“$it”" } ?: "the last one"}")
            return false
        }
        val room = JamLimits.QUEUE_MAX - (_jam.value?.queue?.size ?: return false)
        if (room <= 0) {
            messages.tryEmit(JamResolver.FULL)
            return false
        }
        _import.value = JamImport()
        importJob = scope.launch {
            val held = ArrayList<JamTrackInput>()
            try {
                val r = resolver.stream(
                    source,
                    room,
                    onTitle = { t -> _import.update { it?.copy(title = t) } },
                    onTracks = { batch ->
                        if (playNext) {
                            held += batch
                        } else {
                            addTracks(batch, next = false)
                            _import.update { it?.copy(added = it.added + batch.size) }
                        }
                    },
                ) { p -> _import.update { it?.copy(done = p.done, total = p.total) } }
                if (playNext && held.isNotEmpty()) {
                    addTracks(held, next = true)
                    _import.update { it?.copy(added = held.size) }
                }
                _import.update { it?.copy(title = r.title, unmatched = r.unmatched, note = r.note, finished = true) }
                val done = _import.value
                if (done != null && !done.worthShowing) {
                    _import.value = null
                    messages.tryEmit(done.line)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: JamResolveException) {
                _import.update { it?.copy(error = e.message, finished = true) }
            } catch (e: Exception) {
                failed(e) { error -> _import.update { it?.copy(error = error, finished = true) } }
            }
        }
        return true
    }

    /** Stops the background add; what was added stays. */
    fun cancelImport() {
        val was = _import.value ?: return
        importJob?.cancel()
        _import.value = null
        if (!was.finished) messages.tryEmit("Stopped adding: ${was.added} added")
    }

    fun dismissImport() {
        if (importJob?.isActive != true) _import.value = null
    }

    /** Sends [tracks] in Adds of at most [JamLimits.WINDOW], retrying while the Jam reconnects. */
    private suspend fun addTracks(tracks: List<JamTrackInput>, next: Boolean) {
        // "Play next" puts each Add right after the current song: the last part goes first. With
        // nothing to play on from, it's the same as adding at the end, and the first song starts.
        val after = next && _jam.value?.idle != true
        val parts = tracks.chunked(JamLimits.WINDOW).let { if (after) it.asReversed() else it }
        for (part in parts) {
            var tries = 0
            while (true) {
                if (_jam.value == null) throw kotlinx.coroutines.CancellationException("left the Jam")
                try {
                    backend.jamCommand(JamCommand.Add(part, after))
                    break
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (++tries >= ADD_TRIES) throw e
                    delay(ADD_RETRY_MS)
                }
            }
        }
    }

    /**
     * A played song again. With control it moves to right after the current song and plays, so
     * the played ones keep their order; without, it goes back on the end of the queue.
     */
    fun replay(t: JamTrack) {
        val j = _jam.value ?: return
        scope.launch {
            runCatching {
                if (j.canControl) {
                    JamQueueHistory.playNow(j, t.id).forEach { backend.jamCommand(it) }
                } else {
                    backend.jamCommand(JamCommand.Add(listOf(JamTrackInput(t.videoId, t.title, t.artist, t.durationMs))))
                    messages.tryEmit("Added back to the queue")
                }
            }.onFailure { failed(it) }
        }
    }

    /**
     * Plays [t] now. A song further down moves up first, so the songs it jumps over stay in Up
     * next instead of counting as played ([JamQueueHistory]).
     */
    fun playNow(t: JamTrack) {
        val j = _jam.value ?: return
        if (!j.canControl) {
            messages.tryEmit(JamControl.hint(j))
            return
        }
        val cmds = JamQueueHistory.playNow(j, t.id)
        scope.launch { runCatching { cmds.forEach { backend.jamCommand(it) } }.onFailure { failed(it) } }
    }

    /**
     * Swipes [t] out of the queue: hidden here at once, removed for everyone after [UNDO_MS]
     * unless [undoRemove] comes first.
     */
    fun removeWithUndo(t: JamTrack) {
        val j = _jam.value ?: return
        if (!j.allows(JamCommand.Remove(t.id))) {
            messages.tryEmit(JamControl.hint(j))
            return
        }
        removals.remove(t.id)?.cancel()
        _removing.update { it + t.id }
        _undo.value = JamUndo(t)
        removals[t.id] = scope.launch {
            delay(UNDO_MS)
            removals.remove(t.id)
            if (_undo.value?.track?.id == t.id) _undo.value = null
            runCatching { backend.jamCommand(JamCommand.Remove(t.id)) }.onFailure { failed(it) }
            // Keep it hidden until the host's state no longer has it.
            delay(REMOVED_GRACE_MS)
            _removing.update { it - t.id }
        }
    }

    /** Puts the latest swiped-away track (or cleared songs) back. */
    fun undoRemove() {
        val u = _undo.value ?: return
        _undo.value = null
        if (u.cleared) {
            removals.remove(CLEAR_JOB)?.cancel()
        } else {
            removals.remove(u.track.id)?.cancel()
        }
        _removing.update { it - u.tracks.map { t -> t.id }.toSet() }
    }

    /** The undo bar went away by itself: nothing to undo any more (the removal goes ahead). */
    fun undoExpired(u: JamUndo) {
        if (_undo.value == u) _undo.value = null
    }

    /**
     * Clears the queue for everyone, keeping the song that plays. Needs control (the menu only
     * offers it then) and a 0.7 host. The songs hide at once and can be put back for [UNDO_MS];
     * then one Clear goes out (or, if songs were added meanwhile, a Remove for each hidden one,
     * so the new ones stay).
     */
    fun clearQueue() {
        val j = _jam.value ?: return
        if (!j.canControl) {
            messages.tryEmit(JamControl.hint(j))
            return
        }
        val gone = j.queue.filter { it.id != j.current && it.id !in _removing.value }
        if (gone.isEmpty()) {
            messages.tryEmit("Nothing to clear")
            return
        }
        val ids = gone.map { it.id }.toSet()
        removals.remove(CLEAR_JOB)?.cancel()
        _removing.update { it + ids }
        val u = JamUndo(gone, cleared = true)
        _undo.value = u
        removals[CLEAR_JOB] = scope.launch {
            delay(UNDO_MS)
            removals.remove(CLEAR_JOB)
            if (_undo.value == u) _undo.value = null
            val now = _jam.value
            val left = now?.queue.orEmpty().filter { it.id != now?.current }.map { it.id }.toSet()
            runCatching {
                if ((left - ids - _removing.value).isEmpty()) {
                    backend.jamCommand(JamCommand.Clear)
                } else {
                    for (id in ids) if (id in left) backend.jamCommand(JamCommand.Remove(id))
                }
            }.onFailure { failed(it) }
            delay(REMOVED_GRACE_MS)
            _removing.update { it - ids }
        }
    }

    /**
     * The shuffle button, for the room (#129): every phone shows it the same and anyone with
     * control turns it off. On: Up next is shuffled (the current song plays on; the next one
     * stays if it is about to start). Off: the songs still queued go back to the order the room
     * had before, anything added since after them ([JamShuffle]).
     */
    fun toggleShuffle(random: kotlin.random.Random = kotlin.random.Random.Default) {
        val j = _jam.value ?: return
        if (!j.canControl) {
            messages.tryEmit(JamControl.hint(j))
            return
        }
        val t = clock()
        val gone = removing.value
        val all = j.upNext.filter { it.id != j.current && it.id !in gone }.map { it.id }
        val pos = JamClock.expected(j.positionMs, j.atMs, j.playing, t, j.currentTrack?.durationMs ?: 0)
        val keep = JamShuffle.pinned(pos, j.currentTrack?.durationMs ?: 0, j.playing).coerceAtMost(all.size)
        val head = all.take(keep)
        val order = all.drop(keep)
        if (j.shuffle) {
            command(JamCommand.SetShuffle(false, head + JamShuffle.restoreOrder(order, j.unshuffled)))
            return
        }
        if (order.size < 2) {
            messages.tryEmit("Nothing to shuffle")
            return
        }
        command(JamCommand.SetShuffle(true, head + JamShuffle.shuffled(order, random)))
    }

    /** Shuffles Up next, for everyone (the shuffle button while it is off). */
    fun shuffle(random: kotlin.random.Random = kotlin.random.Random.Default) {
        if (_jam.value?.shuffle != true) toggleShuffle(random)
    }

    /** Hosting: who may control the player. */
    fun setControl(mode: JamControlMode) = scope.launch {
        runCatching { backend.jamSetControl(mode) }.onFailure { failed(it) }
    }

    /** Hosting: gives [member] control, or takes it back (switches to chosen people). */
    fun grantControl(member: Profile, granted: Boolean) = scope.launch {
        runCatching {
            if (_jam.value?.control != JamControlMode.Chosen) backend.jamSetControl(JamControlMode.Chosen)
            backend.jamGrantControl(member.feed, granted)
        }.onFailure { failed(it) }
    }

    /** Hosting: hands the host role to [member]; I stay in the Jam. */
    fun makeHost(member: Profile) = scope.launch {
        runCatching { backend.jamMakeHost(member.feed) }
            .onSuccess { messages.tryEmit("${member.name} is hosting now") }
            .onFailure { failed(it) }
    }

    fun say(text: String) = scope.launch {
        runCatching { backend.jamChat(text) }.onFailure { failed(it) }
    }

    /** Leaves the Jam; a host hands it over unless [endForEveryone]. */
    fun leave(endForEveryone: Boolean) = scope.launch {
        val j = _jam.value ?: return@launch
        runCatching { backend.jamLeave(endForEveryone) }
        // The core reports JamEnded; make sure the screen closes even if it doesn't.
        if (_jam.value?.room == j.room) onEnded(j.chat, if (endForEveryone) "ended" else "left")
    }

    /** Keeps the ended Jam's chat in its conversation on this phone. */
    fun saveChat() {
        val s = ended.value ?: return
        ended.value = null
        logs.add(JamLog.of(s))
        messages.tryEmit("Saved to the chat")
    }

    fun discardChat() {
        ended.value = null
    }

    private fun launchBusy(chat: String, block: suspend () -> Unit) {
        if (_busy.value != null) return
        _busy.value = chat
        scope.launch {
            try {
                block()
            } catch (e: Exception) {
                messages.tryEmit(e.friendly())
            } finally {
                _busy.value = null
            }
        }
    }

    companion object {
        /** [busy] while a personal Jam starts. */
        const val PERSONAL = "jam:personal"
        /** [busy] while joining [host]'s personal Jam. */
        fun friendKey(host: String) = "jam:friend:$host"
        /** [busy] while joining through a Jam link (#130). */
        const val LINK = "jam:link"
        const val RING_MS = 30_000L
        /** Adds by one person this close together are one line ("added 37 songs"). */
        const val COALESCE_MS = 5_000L
        /** A toast waits this long for more of the same burst. */
        const val TOAST_SETTLE_MS = 1_200L
        const val LINES_KEPT = 500
        /** How long a swiped-away track can be put back before it goes for everyone. */
        const val UNDO_MS = 4_000L
        private const val REMOVED_GRACE_MS = 3_000L
        /** The pending Clear's place among [removals] (track ids are never negative). */
        private const val CLEAR_JOB = -1
        private const val ADD_TRIES = 8
        private const val ADD_RETRY_MS = 1_500L
    }
}
