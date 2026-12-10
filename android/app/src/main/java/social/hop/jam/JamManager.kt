package social.hop.jam

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.data.HopBackend
import social.hop.data.model.HopEvent
import social.hop.data.model.Jam
import social.hop.data.model.JamChatLine
import social.hop.data.model.JamCommand
import social.hop.data.model.JamControl
import social.hop.data.model.JamControlMode
import social.hop.data.model.Profile
import social.hop.ui.common.friendly

/** How the Jam screen shows the player: the video, or a record sleeve for music. */
enum class JamMode { Video, Music }

/** An invitation that just arrived while the app is open: a banner offers to join. */
data class JamRinging(val chat: String, val messageId: String, val from: Profile, val title: String)

/** A Jam that just ended for me, whose chat I may save into its conversation. */
data class JamEndedSession(
    val chat: String,
    val title: String,
    val startedAt: Long,
    val endedAt: Long,
    val lines: List<JamChatLine>,
    val reason: String,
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
) {
    private val _jam = MutableStateFlow<Jam?>(null)
    val jam: StateFlow<Jam?> = _jam.asStateFlow()

    private val _lines = MutableStateFlow<List<JamChatLine>>(emptyList())
    val lines: StateFlow<List<JamChatLine>> = _lines.asStateFlow()

    /** The "Leave Jam?" sheet is up. */
    val leaveAsk = MutableStateFlow(false)

    /** The Jam screen is open (otherwise the mini-player shows). */
    val expanded = MutableStateFlow(false)
    val mode = MutableStateFlow(JamMode.Video)

    /** Zen: the Jam screen shows only the player, big, with its controls. */
    val zen = MutableStateFlow(false)

    /** A start or join in progress: the chat it is for. */
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()

    val ringing = MutableStateFlow<JamRinging?>(null)

    /** Set when a Jam ends with something said: the "Save chat?" prompt. */
    val ended = MutableStateFlow<JamEndedSession?>(null)

    /** One-line messages for the snackbar. */
    val messages = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 8)

    private var startedAt = 0L
    private var ringJob: Job? = null

    fun start() {
        scope.launch {
            backend.events.collect { e ->
                when (e) {
                    is HopEvent.JamChanged -> onChanged(e.jam)
                    is HopEvent.JamChat -> _lines.update { l -> if (l.any { it.id == e.line.id }) l else (l + e.line).takeLast(LINES_KEPT) }
                    is HopEvent.JamEnded -> onEnded(e.chat, e.reason)
                    is HopEvent.JamInvited -> ring(JamRinging(e.chat, e.messageId, e.from, e.title))
                    else -> Unit
                }
            }
        }
        // Back from a restart of the UI (the core keeps the room).
        scope.launch {
            runCatching { backend.jamCurrent() }.getOrNull()?.let { j ->
                onChanged(j)
                _lines.value = runCatching { backend.jamChatLog() }.getOrDefault(emptyList())
            }
        }
    }

    private fun onChanged(j: Jam) {
        val was = _jam.value
        // A state older than what is shown (events can race a command's reply) is dropped.
        if (was != null && was.room == j.room && j.rev < was.rev && j.connected == was.connected && j.members == was.members) return
        if (was == null || was.room != j.room) startedAt = clock()
        _jam.value = j
    }

    private fun onEnded(chat: String, reason: String) {
        val j = _jam.value ?: return
        val lines = _lines.value
        _jam.value = null
        _lines.value = emptyList()
        expanded.value = false
        zen.value = false
        when (reason) {
            "ended" -> if (!j.amHost) messages.tryEmit("${j.host.name} ended the Jam")
            "lost" -> messages.tryEmit("Lost the Jam: nobody could be reached")
        }
        if (lines.isNotEmpty()) ended.value = JamEndedSession(chat, j.title, startedAt, clock(), lines, reason)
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

    /** Starts a Jam in [chat] (hosted here) and opens it. */
    fun startJam(chat: String, title: String) = launchBusy(chat) {
        val j = backend.jamStart(chat, title)
        onChanged(j)
        _lines.value = emptyList()
        expanded.value = true
    }

    /** Joins the Jam of the invite [messageId] in [chat] and opens it. */
    fun join(chat: String, messageId: String) {
        ringing.value = null
        val current = _jam.value
        if (current != null) {
            if (current.chat == chat) expanded.value = true else messages.tryEmit("Leave your Jam first")
            return
        }
        launchBusy(chat) {
            val j = backend.jamJoin(chat, messageId)
            onChanged(j)
            _lines.value = runCatching { backend.jamChatLog() }.getOrDefault(emptyList())
            expanded.value = true
        }
    }

    fun invite(chat: String) = scope.launch {
        runCatching { backend.jamInvite(chat) }
            .onSuccess { messages.tryEmit("Invite sent") }
            .onFailure { messages.tryEmit(it.friendly()) }
    }

    fun command(c: JamCommand) {
        val now = _jam.value
        // The host would ignore it: say why instead (the controls are disabled, so this is rare).
        if (now != null && !now.allows(c)) {
            messages.tryEmit(JamControl.hint(now))
            return
        }
        // Optimistic for the person pressing: the host's state replaces it a moment later.
        if (c == JamCommand.Pause || c == JamCommand.Play) {
            _jam.value?.let { j ->
                val now = clock()
                val pos = JamClock.expected(j.positionMs, j.atMs, j.playing, now, j.currentTrack?.durationMs ?: 0)
                _jam.value = j.copy(playing = c == JamCommand.Play && j.current != null, positionMs = pos, atMs = now)
            }
        }
        scope.launch { runCatching { backend.jamCommand(c) }.onFailure { messages.tryEmit(it.friendly()) } }
    }

    /** Hosting: who may control the player. */
    fun setControl(mode: JamControlMode) = scope.launch {
        runCatching { backend.jamSetControl(mode) }.onFailure { messages.tryEmit(it.friendly()) }
    }

    /** Hosting: gives [member] control, or takes it back (switches to chosen people). */
    fun grantControl(member: Profile, granted: Boolean) = scope.launch {
        runCatching {
            if (_jam.value?.control != JamControlMode.Chosen) backend.jamSetControl(JamControlMode.Chosen)
            backend.jamGrantControl(member.feed, granted)
        }.onFailure { messages.tryEmit(it.friendly()) }
    }

    /** Hosting: hands the host role to [member]; I stay in the Jam. */
    fun makeHost(member: Profile) = scope.launch {
        runCatching { backend.jamMakeHost(member.feed) }
            .onSuccess { messages.tryEmit("${member.name} is hosting now") }
            .onFailure { messages.tryEmit(it.friendly()) }
    }

    fun say(text: String) = scope.launch {
        runCatching { backend.jamChat(text) }.onFailure { messages.tryEmit(it.friendly()) }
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
        const val RING_MS = 30_000L
        const val LINES_KEPT = 500
    }
}
