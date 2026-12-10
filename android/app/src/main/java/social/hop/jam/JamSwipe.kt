package social.hop.jam

import kotlin.math.abs
import kotlin.math.sign

/**
 * When a sideways swipe on a queue row takes the song out. Deliberately hard: testers removed
 * songs by accident while scrolling. A swipe has to be clearly sideways before it moves the row
 * at all ([claims]); then the row follows the finger at [DAMPING] of its travel ([shown]), like
 * pulling against a spring, and letting go removes only after the finger has gone [DISTANCE] of
 * the row's width, or flung fast over [FLING_MIN_DISTANCE] of it ([removes]).
 */
object JamSwipe {
    /** The row moves this share of the finger's sideways travel. */
    const val DAMPING = 0.45f

    /** Letting go after the finger has travelled this share of the row's width removes. */
    const val DISTANCE = 0.6f

    /** A fling at least this fast (dp per second)... */
    const val FLING_DP_PER_S = 3_000f

    /** ...removes from this share of the width on, if it goes the way the row was pulled. */
    const val FLING_MIN_DISTANCE = 0.3f

    /** Sideways travel, in touch slops, before the row follows the finger. */
    const val CLAIM_SLOPS = 2f

    /** The sideways travel must be this many times the vertical travel. */
    const val CLAIM_RATIO = 2f

    /**
     * Whether a finger that has moved ([dx], [dy]) px since touching down is swiping the row:
     * true once clearly sideways, false once it is a scroll (it moved a slop vertically first, or
     * went diagonally), null while it is too early to say.
     */
    fun claims(dx: Float, dy: Float, touchSlop: Float): Boolean? {
        val ax = abs(dx)
        val ay = abs(dy)
        return when {
            ay > touchSlop && ay * CLAIM_RATIO > ax -> false
            ax > touchSlop * CLAIM_SLOPS -> ax >= ay * CLAIM_RATIO
            else -> null
        }
    }

    /** Where the row sits for a finger [travelPx] sideways (since the swipe claimed it). */
    fun shown(travelPx: Float): Float = travelPx * DAMPING

    /** Whether the finger has gone far enough that letting go removes (what the row shows in red). */
    fun past(travelPx: Float, widthPx: Float): Boolean = widthPx > 0f && abs(travelPx) / widthPx >= DISTANCE

    /**
     * Whether letting go of a row after the finger travelled [travelPx] sideways (of [widthPx])
     * at [velocityPxPerS] removes it. [density]: px per dp.
     */
    fun removes(travelPx: Float, widthPx: Float, velocityPxPerS: Float, density: Float): Boolean {
        if (widthPx <= 0f || travelPx == 0f) return false
        if (past(travelPx, widthPx)) return true
        val share = abs(travelPx) / widthPx
        val sameWay = sign(travelPx) == sign(velocityPxPerS)
        return sameWay && abs(velocityPxPerS) >= FLING_DP_PER_S * density && share >= FLING_MIN_DISTANCE
    }
}
