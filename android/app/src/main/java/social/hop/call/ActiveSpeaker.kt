package social.hop.call

import kotlin.math.abs

/**
 * Picks who is talking in a group call from each person's incoming audio, for the
 * picture-in-picture window. Levels are smoothed, and the pick only moves to someone clearly
 * louder than the current speaker and no sooner than [holdMs] after the last move, so the
 * picture doesn't flicker between people.
 */
class ActiveSpeaker(private val holdMs: Long = 1_200, private val floor: Float = 350f) {
    private val levels = HashMap<String, Float>()
    var current: String? = null
        private set
    private var since = Long.MIN_VALUE / 2

    /** Feeds one 20 ms frame from [leg]; returns the speaker after it. */
    @Synchronized
    fun push(leg: String, pcm: ShortArray, now: Long): String? = level(leg, meanAbs(pcm), now)

    @Synchronized
    fun level(leg: String, level: Float, now: Long): String? {
        val smoothed = (levels[leg] ?: 0f) * 0.7f + level * 0.3f
        levels[leg] = smoothed
        val cur = current
        val curLevel = cur?.let { levels[it] } ?: 0f
        if (leg != cur && smoothed >= floor && smoothed > curLevel * 1.6f && now - since >= holdMs) {
            current = leg
            since = now
        } else if (cur == null && smoothed >= floor) {
            current = leg
            since = now
        }
        return current
    }

    @Synchronized
    fun remove(leg: String) {
        levels.remove(leg)
        if (current == leg) current = null
    }

    @Synchronized
    fun clear() {
        levels.clear()
        current = null
    }

    companion object {
        /** Mean absolute sample value over every 4th sample: cheap and good enough here. */
        fun meanAbs(pcm: ShortArray): Float {
            if (pcm.isEmpty()) return 0f
            var sum = 0L
            var n = 0
            var i = 0
            while (i < pcm.size) {
                sum += abs(pcm[i].toInt())
                n++
                i += 4
            }
            return sum.toFloat() / n
        }
    }
}
