package social.hop.jam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Swipe-to-remove on queue rows: hard on purpose. */
class JamSwipeTest {
    private val slop = 24f
    private val width = 1000f
    private val density = 2.5f

    @Test
    fun aVerticalScrollOrADriftNeverClaimsTheRow() {
        // Scrolling, with the usual sideways wobble.
        assertEquals(false, JamSwipe.claims(10f, 30f, slop))
        assertEquals(false, JamSwipe.claims(40f, 30f, slop))
        // Diagonal: not clearly sideways.
        assertEquals(false, JamSwipe.claims(60f, 40f, slop))
        // A small sideways drift: not yet anything.
        assertNull(JamSwipe.claims(30f, 4f, slop))
        assertNull(JamSwipe.claims(-47f, 10f, slop))
        // Clearly sideways, either way.
        assertEquals(true, JamSwipe.claims(50f, 10f, slop))
        assertEquals(true, JamSwipe.claims(-60f, 0f, slop))
    }

    @Test
    fun theRowFollowsAtADampedRate() {
        assertEquals(45f, JamSwipe.shown(100f), 0.01f)
        assertEquals(-270f, JamSwipe.shown(-600f), 0.01f)
        // Even at the removal point the row has only moved about a quarter of its width.
        assertTrue(JamSwipe.shown(width * JamSwipe.DISTANCE) < width * 0.3f)
    }

    @Test
    fun lettingGoRemovesOnlyPastSixtyPercent() {
        assertFalse(JamSwipe.removes(300f, width, 0f, density))
        assertFalse(JamSwipe.removes(-500f, width, 0f, density))
        assertFalse(JamSwipe.removes(599f, width, 0f, density))
        assertTrue(JamSwipe.removes(600f, width, 0f, density))
        assertTrue(JamSwipe.removes(-720f, width, 0f, density))
        // Past the mark, a fast fling back the other way still counts the distance.
        assertTrue(JamSwipe.removes(650f, width, -9_000f, density))
        assertFalse(JamSwipe.removes(0f, width, 9_000f, density))
        assertFalse(JamSwipe.removes(650f, 0f, 0f, density))
    }

    @Test
    fun onlyAVeryFastFlingRemovesSooner() {
        val fast = JamSwipe.FLING_DP_PER_S * density
        assertTrue(JamSwipe.removes(310f, width, fast, density))
        assertTrue(JamSwipe.removes(-310f, width, -fast, density))
        // Too short, too slow, or flung back the other way.
        assertFalse(JamSwipe.removes(250f, width, fast * 3, density))
        assertFalse(JamSwipe.removes(310f, width, fast * 0.9f, density))
        assertFalse(JamSwipe.removes(310f, width, -fast, density))
        // What used to remove (half the row, or a 2,000 dp/s fling over a quarter) no longer does.
        assertFalse(JamSwipe.removes(500f, width, 0f, density))
        assertFalse(JamSwipe.removes(260f, width, 2_000f * density, density))
    }
}
