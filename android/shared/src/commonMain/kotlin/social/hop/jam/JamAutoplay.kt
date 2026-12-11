package social.hop.jam

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import social.hop.data.model.Jam

/**
 * #125: Keep it going, on the room's acting phone. Watches the room; when [JamKeepGoing.shouldAdd]
 * says so, asks [radio] for what plays on from the last song and adds [JamKeepGoing.ADD] of
 * them, marked as suggestions. Once per last song: if YouTube has nothing (or can't be reached)
 * it waits for the queue to change, never retrying in a loop. Derived from BitChord's AutoPlay
 * (kushagrasinghx/BitChord `playback/Autoplay.kt`, GPL-3.0): one supplier per room, chosen the
 * same way on every phone.
 */
class JamAutoplay(
    private val jams: JamManager,
    private val radio: JamRadio,
    private val scope: CoroutineScope,
    /** This phone's player is playing out loud (not held back while the app is hidden). */
    private val listeningHere: () -> Boolean = { true },
) {
    /** The last song suggestions were asked for (room, track id): asked once each. */
    private var asked: Pair<String, Int>? = null
    private var job: Job? = null

    fun start() {
        scope.launch {
            combine(jams.jam, jams.keepGoing, jams.removing) { j, on, gone -> Triple(j, on, gone) }
                .collect { (j, on, gone) -> if (j != null) consider(j, on, gone) }
        }
    }

    private fun consider(j: Jam, on: Boolean, gone: Set<Int>) {
        if (!on || !j.amHost) return
        if (!JamKeepGoing.shouldAdd(j, on, gone, listeningHere())) return
        val seed = j.currentTrack ?: return
        val key = j.room to seed.id
        if (asked == key || job?.isActive == true) return
        asked = key
        job = scope.launch {
            val found = radio.suggest(seed.videoId, seed.durationMs, JamKeepGoing.known(j), JamKeepGoing.ADD) ?: return@launch
            // Still wanted: the room may have moved on, been paused or switched off meanwhile.
            val now = jams.jam.value ?: return@launch
            if (now.room != j.room || now.current != seed.id) return@launch
            if (!JamKeepGoing.shouldAdd(now, jams.keepGoing.value, jams.removing.value, listeningHere())) return@launch
            val fresh = found.filter { it.videoId !in JamKeepGoing.known(now) }.take(JamKeepGoing.ADD)
            jams.addSuggested(fresh)
        }
    }
}
