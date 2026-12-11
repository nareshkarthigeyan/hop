package social.hop.service

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import social.hop.data.HopBackend

/**
 * reconnect (#124): Hop must never stay stuck offline. A phone once showed as
 * offline to everyone, and saw nobody, until Hop was force-closed: the
 * networking got stuck after a network switch or a long sleep and never
 * recovered by itself.
 *
 * [check] runs every few seconds while the app is on screen (and at the
 * service's cadence in the background). When the phone has a working
 * (validated) network but the node has had no relay and no peer for
 * [STUCK_MS], it escalates:
 *  1. tells the core the network changed: paths are re-checked, dial
 *     back-offs are forgotten and pubs redialed at once;
 *  2. still nothing [ESCALATE_MS] later: restarts the networking layer
 *     in-process, as a cold start would (identity and data stay).
 *
 * Restarts are rate-limited ([RESTART_MIN_MS], doubling after each one that
 * did not help, up to [RESTART_MAX_MS]) so a phone that is really offline
 * does not churn its battery. Every step is logged.
 *
 * No loop of its own: callers drive [check] (tests on a fake clock).
 */
class NetworkWatchdog(
    private val backend: HopBackend,
    /** The phone has a network Android validated (reaches the internet). */
    private val hasNetwork: () -> Boolean,
    private val clock: () -> Long,
    private val log: (String) -> Unit = { msg -> runCatching { android.util.Log.i(TAG, msg) } },
) {
    enum class Action { None, Nudged, Restarted }

    private val lock = Mutex()
    private var stuckSince: Long? = null
    private var nudgedAt: Long? = null
    private var lastRestart: Long? = null
    /** Restarts in a row that did not bring the node back. */
    private var failedRestarts = 0
    private var pubMissingSince: Long? = null
    private var lastPubNudge: Long? = null
    private var lastEvent: Long? = null

    /** Restarts so far (tests, logs). */
    @Volatile var restarts: Int = 0
        private set

    /**
     * Android saw a network change, or the app came back to the front: tell
     * the core at once. Callbacks firing together (within [EVENT_DEBOUNCE_MS])
     * count once; the core folds longer bursts into one redial now and one
     * after the network settles.
     */
    suspend fun networkEvent(why: String) {
        val now = clock()
        val last = lastEvent
        if (last != null && now - last in 0 until EVENT_DEBOUNCE_MS) return
        lastEvent = now
        log("network event ($why): telling the core")
        runCatching { backend.networkChanged() }
    }

    /** One look at the node; escalates if it has been stuck long enough. */
    suspend fun check(): Action = lock.withLock {
        val now = clock()
        val h = runCatching { backend.linkHealth() }.getOrNull()
        if (h == null) {
            // Not running (stopped on purpose, or not opened yet): nothing to heal.
            reset()
            return Action.None
        }
        if (h.relayConnected || h.peers > 0) {
            stuckSince?.let { log("connected again after ${(now - it) / 1000} s (relay=${h.relayConnected}, peers=${h.peers})") }
            failedRestarts = 0
            reset()
            return checkPub(now, h.pubs > 0 && !h.pubConnected)
        }
        if (!hasNetwork()) {
            // Really offline: nothing to fix until Android has a network again.
            reset()
            return Action.None
        }
        val since = stuckSince ?: now.also {
            stuckSince = it
            log("network works but no relay and no peers; watching")
        }
        val nudged = nudgedAt
        if (nudged == null) {
            if (now - since < STUCK_MS) return Action.None
            log("stuck for ${(now - since) / 1000} s: network change and redial")
            nudgedAt = now
            runCatching { backend.networkChanged() }
            return Action.Nudged
        }
        if (now - nudged < ESCALATE_MS) return Action.None
        val wait = restartWait()
        val last = lastRestart
        if (last != null && now - last < wait) return Action.None
        log("still stuck ${(now - since) / 1000} s after the redial: restarting the network (restart ${restarts + 1}, next one no sooner than ${restartWait(failedRestarts + 1) / 1000} s)")
        lastRestart = now
        failedRestarts++
        restarts++
        runCatching { backend.restartNetwork() }.onFailure { log("restart failed: $it") }
        // Watch the fresh stack from scratch: a cold start needs a moment too.
        stuckSince = clock()
        nudgedAt = null
        return Action.Restarted
    }

    /**
     * Relay up but no pub for a long while: the pub may be waiting out a
     * back-off earned while offline. Nudge (never restart) at most once per
     * [PUB_NUDGE_EVERY_MS].
     */
    private suspend fun checkPub(now: Long, missing: Boolean): Action {
        if (!missing || !hasNetwork()) {
            pubMissingSince = null
            return Action.None
        }
        val since = pubMissingSince ?: now.also { pubMissingSince = it }
        val last = lastPubNudge
        if (now - since < PUB_NUDGE_EVERY_MS || (last != null && now - last < PUB_NUDGE_EVERY_MS)) return Action.None
        lastPubNudge = now
        log("relay up but no pub for ${(now - since) / 1000} s: redialing pubs")
        runCatching { backend.networkChanged() }
        return Action.Nudged
    }

    private fun reset() {
        stuckSince = null
        nudgedAt = null
    }

    private fun restartWait(failed: Int = failedRestarts): Long {
        if (failed <= 1) return RESTART_MIN_MS
        val shift = (failed - 1).coerceAtMost(10)
        return (RESTART_MIN_MS shl shift).coerceAtMost(RESTART_MAX_MS)
    }

    companion object {
        private const val TAG = "HopWatchdog"
        /** No relay and no peer this long, with a working network: nudge. */
        const val STUCK_MS = 15_000L
        /** Still nothing this long after the nudge: restart. */
        const val ESCALATE_MS = 15_000L
        /** At most one restart per this long... */
        const val RESTART_MIN_MS = 2 * 60_000L
        /** ...doubling after each one that did not help, up to this. */
        const val RESTART_MAX_MS = 30 * 60_000L
        const val PUB_NUDGE_EVERY_MS = 60_000L
        const val EVENT_DEBOUNCE_MS = 300L
        /** How often the app checks while on screen. */
        const val FOREGROUND_EVERY_MS = 5_000L
    }
}
