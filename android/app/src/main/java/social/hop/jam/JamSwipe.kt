package social.hop.jam

import kotlin.math.abs
import kotlin.math.sign

/**
 * When a sideways swipe on a queue row takes the song out. Deliberately hard: testers removed
 * songs by accident while scrolling. A swipe has to be clearly sideways before it moves the row
 * at all ([claims]), and then go past half the row, or be a fast fling over a quarter of it
 * ([removes]).
 */
object JamSwipe {
    /** Letting go past this share of the row's width removes. */
    const val DISTANCE = 0.5f

    /** A fling at least this fast (dp per second)... */
    const val FLING_DP_PER_S = 2_000f

    /** ...removes from this share of the width on, if it goes the way the row was pulled. */
    const val FLING_MIN_DISTANCE = 0.25f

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

    /**
     * Whether letting go of a row pulled [offsetPx] sideways (of [widthPx]) at [velocityPxPerS]
     * removes it. [density]: px per dp.
     */
    fun removes(offsetPx: Float, widthPx: Float, velocityPxPerS: Float, density: Float): Boolean {
        if (widthPx <= 0f || offsetPx == 0f) return false
        val share = abs(offsetPx) / widthPx
        if (share >= DISTANCE) return true
        val sameWay = sign(offsetPx) == sign(velocityPxPerS)
        return sameWay && abs(velocityPxPerS) >= FLING_DP_PER_S * density && share >= FLING_MIN_DISTANCE
    }
}
