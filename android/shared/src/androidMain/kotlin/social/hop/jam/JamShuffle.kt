/*
 * Adapted from BitChord, app/src/main/java/com/music/bitchord/playback/QueueShuffle.kt
 * (shuffle as an edit to the queue that can be turned off again, restoreOrder,
 * avoidIdentityShuffle, the "next track is imminent" rule and the shuffle tap window).
 * Copyright BitChord contributors. Licensed under the GNU GPL v3 (GPL-3.0); Hop is
 * GPL-3.0-or-later. https://github.com/kushagrasinghx/BitChord
 */
package social.hop.jam

import kotlin.random.Random

/**
 * Shuffle as an edit to the shared queue, not a playback mode: what Up next shows is what plays,
 * in that order, for everyone (one `Shuffle` command, as before). Turning it on remembers the
 * order Up next was in; turning it off puts the songs still queued back in that order, with
 * anything added since kept at the end ([restoreOrder]). The remembered order is this phone's
 * only: nothing about it goes on the wire.
 */
object JamShuffle {
    /** How long the shuffle button ignores further taps after one lands (BitChord's window). */
    const val TAP_WINDOW_MS = 400L

    /** Within this much of the current song's end, the next song keeps its place (it's about to play). */
    const val IMMINENT_MS = 5_000L

    /**
     * [order] shuffled, never back in the same order when at least two songs can move (then the
     * first goes to the end, as BitChord does).
     */
    fun shuffled(order: List<Int>, random: Random = Random.Default): List<Int> {
        if (order.size <= 1) return order
        val s = order.shuffled(random)
        return if (s != order) s else s.drop(1) + s.first()
    }

    /**
     * Where the songs of [upcoming] (ids, as Up next stands now) go once [original] is put back:
     * each song still queued goes back to where it stood in the old order; whatever is left over
     * was added after the shuffle and keeps its place at the end. Songs [original] names that
     * have since gone are skipped.
     */
    fun restoreOrder(upcoming: List<Int>, original: List<Int>): List<Int> {
        val queued = upcoming.toHashSet()
        val back = original.filter { it in queued }.distinct()
        val placed = back.toHashSet()
        return back + upcoming.filter { it !in placed }
    }

    /**
     * How many songs at the head of Up next stay where they are: the next one when the current
     * song is within [IMMINENT_MS] of its end (everyone already sees it coming next), else none.
     */
    fun pinned(positionMs: Long, durationMs: Long, playing: Boolean): Int =
        if (playing && durationMs > 0 && durationMs - positionMs in 0..IMMINENT_MS) 1 else 0
}
