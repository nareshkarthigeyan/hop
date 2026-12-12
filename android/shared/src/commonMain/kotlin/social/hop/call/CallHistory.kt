package social.hop.call

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import social.hop.data.model.CallState
import social.hop.data.model.FeedId

enum class CallDirection { Incoming, Outgoing }

/** How a call went, from this phone's side. */
enum class CallOutcome {
    /** It connected (any length). */
    Answered,
    /** It rang here and nobody picked up (or the caller gave up first). */
    Missed,
    /** Turned down: by me (incoming) or by them (outgoing). */
    Declined,
    /** I called and nobody picked up (busy, ring timeout, or I hung up first). */
    NoAnswer,
    /** Never got going: unreachable, refused, connection lost before it connected. */
    Failed,
}

/**
 * One call in the local history (this phone only; nothing is sent anywhere).
 *
 * A one-to-one call has [peer] and no [groupId]; a group call has [groupId] (the group's id)
 * and [peer] is who rang me, or the first person I rang.
 */
data class CallLogEntry(
    /** The call id (one-to-one) or session (group call). Unique in the history. */
    val id: String,
    val peer: FeedId?,
    val groupId: String?,
    val direction: CallDirection,
    val video: Boolean,
    /** When it started ringing (ms since the epoch). */
    val startedAt: Long,
    /** Time connected; 0 unless [outcome] is [CallOutcome.Answered]. */
    val durationMs: Long,
    val outcome: CallOutcome,
) {
    val isGroup: Boolean get() = groupId != null
}

/** Turns a finished call into its history entry. Pure, so the mapping is unit tested. */
object CallLog {
    private val NO_ANSWER = setOf("no answer", "no_answer", "timeout", "missed", "hangup", "busy")
    /** "not following": the callee takes calls only from people they follow (see [CallGate]). */
    private val DECLINED = setOf("declined", CallGate.NOT_FOLLOWING)

    /** The outcome of a call that never connected, from its end reason. */
    fun unansweredOutcome(outgoing: Boolean, reason: String): CallOutcome = when {
        outgoing && reason in DECLINED -> CallOutcome.Declined
        outgoing && reason in NO_ANSWER -> CallOutcome.NoAnswer
        outgoing -> CallOutcome.Failed
        // Incoming: I turned it down ("declined"; "hangup" when ended from the notification).
        reason == "declined" || reason == "hangup" -> CallOutcome.Declined
        // A call turned away because we don't follow each other rang nowhere: Missed, so I can
        // see who tried and follow them back.
        reason == "missed" || reason == "ended" || reason == "busy" || reason == "timeout" || reason == CallGate.NOT_FOLLOWING -> CallOutcome.Missed
        else -> CallOutcome.Failed
    }

    /**
     * The entry for [call], which must have ended (null otherwise). A group call I placed is
     * judged by how its legs ended: all turned down is Declined, any left ringing is No answer.
     */
    fun entryFor(call: CallUi, endedAt: Long): CallLogEntry? {
        val end = call.state as? CallState.Ended ?: return null
        val answered = call.activeSince != null
        val outcome = when {
            answered -> CallOutcome.Answered
            call.isGroup && call.outgoing && call.legs.isNotEmpty() -> {
                val reasons = call.legs.map { (it.state as? CallState.Ended)?.reason ?: end.reason }
                when {
                    reasons.all { it in DECLINED } -> CallOutcome.Declined
                    reasons.any { it in NO_ANSWER } -> CallOutcome.NoAnswer
                    else -> CallOutcome.Failed
                }
            }
            else -> unansweredOutcome(call.outgoing, end.reason)
        }
        return CallLogEntry(
            id = call.callId,
            peer = (call.legs.firstOrNull()?.peer ?: call.peer).feed,
            groupId = if (call.isGroup) call.groupId ?: call.session?.let { "session:$it" } else null,
            direction = if (call.outgoing) CallDirection.Outgoing else CallDirection.Incoming,
            video = call.video,
            startedAt = call.startedAt.takeIf { it > 0 } ?: call.activeSince ?: endedAt,
            durationMs = if (answered) (endedAt - call.activeSince!!).coerceAtLeast(0) else 0,
            outcome = outcome,
        )
    }

    // ---- Storage format: one entry per line, tab-separated, "-" for none. ----------------

    private const val VERSION = "c1"

    fun encode(e: CallLogEntry): String = listOf(
        VERSION, e.id, e.peer ?: "-", e.groupId ?: "-", e.direction.name, if (e.video) "v" else "a",
        e.startedAt.toString(), e.durationMs.toString(), e.outcome.name,
    ).joinToString("\t")

    /** Null for a line this build can't read (damaged, or from a newer format). */
    fun decode(line: String): CallLogEntry? {
        val f = line.split('\t')
        if (f.size != 9 || f[0] != VERSION) return null
        return runCatching {
            CallLogEntry(
                id = f[1].takeIf { it.isNotEmpty() && it != "-" } ?: return null,
                peer = f[2].takeIf { it != "-" },
                groupId = f[3].takeIf { it != "-" },
                direction = CallDirection.valueOf(f[4]),
                video = f[5] == "v",
                startedAt = f[6].toLong(),
                durationMs = f[7].toLong().coerceAtLeast(0),
                outcome = CallOutcome.valueOf(f[8]),
            )
        }.getOrNull()
    }
}

/** Where the history is kept. */
interface CallLogStore {
    suspend fun load(): List<CallLogEntry>
    suspend fun save(entries: List<CallLogEntry>)
}

class MemoryCallLogStore(initial: List<CallLogEntry> = emptyList()) : CallLogStore {
    @Volatile var saved: List<CallLogEntry> = initial
        private set
    override suspend fun load(): List<CallLogEntry> = saved
    override suspend fun save(entries: List<CallLogEntry>) { saved = entries }
}

/** A small text file in the app's private storage, rewritten whole (atomically) on each change. */
class FileCallLogStore(private val file: File) : CallLogStore {
    override suspend fun load(): List<CallLogEntry> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        runCatching { if (file.exists()) file.readLines().mapNotNull(CallLog::decode) else emptyList() }.getOrDefault(emptyList())
    }

    override suspend fun save(entries: List<CallLogEntry>) = kotlinx.coroutines.withContext(Dispatchers.IO) {
        runCatching {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(entries.joinToString("\n", transform = CallLog::encode))
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
        Unit
    }
}

/**
 * The call history: every call this phone took part in, oldest first, kept on this phone
 * only (at most [CAP] entries). [CallManager] records each call as it ends.
 *
 * For the chat screens: [forPeer] gives one person's one-to-one calls, [forGroup] a group's
 * calls, each oldest first (the chat timeline's order), so they can be merged into the
 * message list by [CallLogEntry.startedAt]. Show each with `ui.call.CallLogRow`.
 */
class CallHistory(private val store: CallLogStore, private val scope: CoroutineScope) {
    private val _entries = MutableStateFlow<List<CallLogEntry>>(emptyList())
    val entries: StateFlow<List<CallLogEntry>> = _entries.asStateFlow()
    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()
    private val saving = Mutex()

    init {
        scope.launch {
            val stored = runCatching { store.load() }.getOrDefault(emptyList())
            _entries.update { recorded -> merge(stored, recorded) }
            _loaded.value = true
        }
    }

    fun record(entry: CallLogEntry) {
        _entries.update { merge(it, listOf(entry)) }
        persist()
    }

    fun forPeer(feed: FeedId): Flow<List<CallLogEntry>> =
        entries.map { all -> all.filter { it.groupId == null && it.peer == feed } }.distinctUntilChanged()

    fun forGroup(groupId: String): Flow<List<CallLogEntry>> =
        entries.map { all -> all.filter { it.groupId == groupId } }.distinctUntilChanged()

    fun clear() {
        _entries.value = emptyList()
        persist()
    }

    private fun persist() {
        scope.launch { saving.withLock { runCatching { store.save(_entries.value) } } }
    }

    companion object {
        const val CAP = 500

        /** Later entries replace earlier ones with the same id; oldest first, capped. */
        internal fun merge(a: List<CallLogEntry>, b: List<CallLogEntry>): List<CallLogEntry> {
            val byId = LinkedHashMap<String, CallLogEntry>()
            for (e in a + b) byId[e.id] = e
            return byId.values.sortedBy { it.startedAt }.takeLast(CAP)
        }
    }
}
