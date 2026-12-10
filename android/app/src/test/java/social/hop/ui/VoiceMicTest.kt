package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.ui.messages.MicGesture
import social.hop.ui.messages.MicOutcome
import social.hop.ui.messages.MicPhysics

class VoiceMicTest {
    @Test fun micFollowsAtAboutHalfSpeedAtFirst() {
        val x = MicPhysics.micX(-20f)
        assertEquals(-10f, x, 0.5f)
    }

    @Test fun micResistsMoreNearTheCancelPoint() {
        // Each further 20dp of finger moves the mic less than the last.
        var last = 0f
        var lastStep = Float.MAX_VALUE
        for (d in 20..200 step 20) {
            val x = MicPhysics.micX(-d.toFloat())
            val step = last - x
            assertTrue("moves left at $d", x < last)
            assertTrue("stiffens at $d", step <= lastStep + 1e-3f)
            last = x
            lastStep = step
        }
        assertTrue("never passes its limit", MicPhysics.micX(-10_000f) >= -MicPhysics.MAX_X)
    }

    @Test fun rightAndDownBarelyMove() {
        assertTrue(MicPhysics.micX(400f) <= 8f)
        assertTrue(MicPhysics.micY(400f) <= 8f)
    }

    @Test fun cancelAndLockProgress() {
        assertEquals(0f, MicPhysics.cancelProgress(0f, 0f), 0f)
        assertEquals(0.5f, MicPhysics.cancelProgress(-MicPhysics.CANCEL / 2, 0f), 1e-4f)
        assertEquals(1f, MicPhysics.cancelProgress(-MicPhysics.CANCEL * 3, 0f))
        assertEquals(1f, MicPhysics.lockProgress(0f, -MicPhysics.LOCK))
        // Whichever way the finger went further wins.
        assertEquals(0f, MicPhysics.cancelProgress(-30f, -80f))
        assertEquals(0f, MicPhysics.lockProgress(-120f, -30f))
    }

    @Test fun hintFadesAsCancelNears() {
        assertEquals(1f, MicPhysics.hintAlpha(0f))
        assertTrue(MicPhysics.hintAlpha(0.9f) < MicPhysics.hintAlpha(0.3f))
        assertTrue(MicPhysics.hintAlpha(1f) > 0f)
    }

    @Test fun plainReleaseSends() {
        val g = MicGesture()
        g.move(-20f, 4f)
        assertEquals(MicOutcome.Send, g.release(1_200))
    }

    @Test fun quickTapIsATap() {
        val g = MicGesture()
        g.move(2f, -3f)
        assertEquals(MicOutcome.Tap, g.release(120))
        // A long hold without moving still sends.
        assertEquals(MicOutcome.Send, MicGesture().release(900))
    }

    @Test fun slidingPastTheThresholdArmsCancelOnce() {
        val g = MicGesture()
        assertNull(g.move(-60f, 0f))
        assertEquals(MicGesture.Event.CancelArmed, g.move(-MicPhysics.CANCEL - 1, 0f))
        assertNull(g.move(-MicPhysics.CANCEL - 30, 0f))
        assertEquals(MicOutcome.Cancel, g.release(2_000))
    }

    @Test fun slidingBackDisarms() {
        val g = MicGesture()
        g.move(-MicPhysics.CANCEL - 5, 0f)
        assertEquals(MicGesture.Event.CancelDisarmed, g.move(-40f, 0f))
        assertFalse(g.cancelArmed)
        assertEquals(MicOutcome.Send, g.release(2_000))
    }

    @Test fun slidingUpLocksAndStaysLocked() {
        val g = MicGesture()
        assertNull(g.move(0f, -40f))
        assertEquals(MicGesture.Event.Locked, g.move(0f, -MicPhysics.LOCK))
        assertTrue(g.locked)
        // Once locked, the finger no longer drives it.
        assertNull(g.move(-400f, 0f))
        assertEquals(MicOutcome.Locked, g.release(3_000))
    }
}
