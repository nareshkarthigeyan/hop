package social.hop.service

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import social.hop.AppContainer
import social.hop.data.NudgeKind
import social.hop.data.NudgeMark
import social.hop.data.NudgeRules
import social.hop.data.NudgeWar
import social.hop.data.model.ChatAppKind
import social.hop.data.model.FeedId
import social.hop.data.model.HopEvent
import social.hop.ui.common.friendly
import java.time.ZoneId

/**
 * chat lane (#99): nudges as they happen on this phone: sending one with a kind, the pop-up for
 * an incoming one ([incoming]), the screen shake ([shakes]) and the vibration. War counts and
 * the wait before the next nudge come from the nudges the core holds ([marks]), the same ones the
 * chat counts, so the pop-up, the notification and the profile agree with the chat, also after
 * Hop was killed.
 */
class NudgeCenter(private val context: Context?, private val container: AppContainer) {

    /** An incoming nudge for the pop-up. */
    data class Incoming(val feed: FeedId, val name: String, val kind: NudgeKind, val ts: Long, val war: Int, val combo: Boolean)

    /** One shake of the screen: [tier] grows with the war. */
    data class Shake(val kind: NudgeKind, val tier: Int, val id: Long)

    private val prefs = context?.getSharedPreferences("hop_nudges", Context.MODE_PRIVATE)
    /** Kinds that came in as records (feed → when, kind), for the nudge they follow. */
    private val kinds = MutableStateFlow<Map<FeedId, Pair<Long, NudgeKind>>>(emptyMap())

    private val _incoming = MutableStateFlow<Incoming?>(null)
    val incoming: StateFlow<Incoming?> = _incoming.asStateFlow()

    private val _shakes = MutableSharedFlow<Shake>(extraBufferCapacity = 4)
    val shakes: SharedFlow<Shake> = _shakes.asSharedFlow()

    private val _changes = MutableSharedFlow<FeedId>(extraBufferCapacity = 8)

    /** A nudge with this friend went out or came in (a wait shown for them may have changed). */
    val changes: SharedFlow<FeedId> = _changes.asSharedFlow()

    /** Our nudges, oldest first, as the chat has them (none when the core can't say). */
    suspend fun marks(feed: FeedId): List<NudgeMark> =
        runCatching { container.backend.nudgesWith(feed, MARKS) }.getOrDefault(emptyList())

    /** How long before I can nudge [feed] (0: now): an hour after my last, or at once to answer theirs in a war. */
    suspend fun waitMs(feed: FeedId): Long = NudgeRules.waitMs(container.clock(), marks(feed))

    /** "Wake up" goes once a day per friend. */
    fun wakeUsed(feed: FeedId): Boolean =
        NudgeWar.wakeUsed(prefs?.getLong("wake:$feed", 0L)?.takeIf { it > 0 }, container.clock(), ZoneId.systemDefault())

    /** Sends a nudge of [kind]. Returns the war count after it (0: none). */
    suspend fun send(feed: FeedId, kind: NudgeKind): Int {
        if (kind == NudgeKind.WAKE && wakeUsed(feed)) throw social.hop.data.model.HopException.Invalid("You can wake them up once a day")
        val ts = container.backend.nudgeWith(feed, ChatAppKind.NUDGE_KIND, kind.encode())
        if (kind == NudgeKind.WAKE) prefs?.edit()?.putLong("wake:$feed", ts)?.apply()
        if (_incoming.value?.feed == feed) _incoming.value = null
        _changes.tryEmit(feed)
        return NudgeWar.current(marks(feed), container.clock())
    }

    /**
     * Sends a nudge of [kind] and says how it went ("You waved at Aria", "Nudge war: 3 🔥"). It
     * runs on the app's scope: the sheet a kind is picked in closes as it sends, and a send tied
     * to the sheet was cancelled with it ("Cancelled.", though the nudge went out).
     */
    fun nudge(feed: FeedId, name: String, kind: NudgeKind) {
        container.scope.launch {
            runCatching { send(feed, kind) }
                .onSuccess { war -> container.toast(if (war >= 2) NudgeWar.label(war) else kind.myLine(name)) }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }

    fun dismiss() {
        _incoming.value = null
    }

    /**
     * Watches [events] for kind records on a collector of its own. The core reports a nudge
     * ([HopEvent.Nudged]) before the kind record that follows it in the feed, so a caller that
     * waits in [received] from inside its own event loop would never see the kind (#124: a Wave
     * popped up as a poke).
     */
    fun listen(scope: CoroutineScope, events: Flow<HopEvent>): Job =
        scope.launch(start = CoroutineStart.UNDISPATCHED) { events.collect { runCatching { onEvent(it) } } }

    /** Events: a kind record ahead of (or just after) its nudge. */
    fun onEvent(event: HopEvent) {
        if (event is HopEvent.ChatApp && event.kind == ChatAppKind.NUDGE_KIND && event.chat == event.fromFeed) {
            kinds.value = kinds.value + (event.fromFeed to (container.clock() to NudgeKind.decode(event.data)))
        }
    }

    /**
     * A nudge from [feed] arrived: wait briefly for its kind, log it, and return what to show.
     * Old apps send no kind (a poke).
     */
    suspend fun received(feed: FeedId, ts: Long, name: String): Incoming {
        val since = container.clock() - 2_000
        val kind = withTimeoutOrNull(1_200) {
            kinds.first { (it[feed]?.first ?: 0L) >= since }[feed]!!.second
        } ?: NudgeKind.DEFAULT
        kinds.value = kinds.value - feed
        // This nudge with the kind that came with it (its record may not be stored yet).
        val marks = (marks(feed).filterNot { !it.fromMe && it.ts == ts } + NudgeMark(false, ts, kind)).sortedBy { it.ts }
        val at = marks.indexOfLast { !it.fromMe && it.ts == ts }
        _changes.tryEmit(feed)
        return Incoming(feed, name, kind, ts, NudgeWar.current(marks, container.clock()), NudgeWar.highFiveCombo(marks, at))
    }

    /** Shows the pop-up (app in front), shakes (the screen skips it with reduced motion) and buzzes. */
    fun popUp(i: Incoming) {
        _incoming.value = i
        _shakes.tryEmit(Shake(i.kind, NudgeWar.tier(i.war), container.clock()))
        buzz(i.kind, NudgeWar.tier(i.war))
    }

    /** Buzzes [kind]'s pattern, harder in a big war. Never during Do Not Disturb. */
    fun buzz(kind: NudgeKind, tier: Int = 0) {
        val ctx = context ?: return
        if (quiet(ctx)) return
        runCatching {
            val v = if (Build.VERSION.SDK_INT >= 31) {
                ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!v.hasVibrator()) return
            val pattern = kind.pattern + if (tier >= 2) longArrayOf(80, 60, 60, 60) else longArrayOf()
            val amp = IntArray(pattern.size) { i -> if (i % 2 == 0) 0 else (kind.amplitude + tier * 20).coerceAtMost(255) }
            v.vibrate(VibrationEffect.createWaveform(pattern, amp, -1))
        }
    }

    companion object {
        /** Nudges read for a war count: far more than any war's tail. */
        private const val MARKS = 200

        /** Do Not Disturb (anything but "all"): no buzz, no sound. */
        fun quiet(ctx: Context): Boolean = runCatching {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        }.getOrDefault(false)
    }
}
