package social.hop.ui

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.media.ZoomMath
import social.hop.ui.common.ScreenshotGuard

class PhotoGuardTest {
    private val w = 1080f
    private val h = 2340f

    @Test
    fun theStepThatEndsAGestureChangesNothing() {
        // The last finger lifting leaves no pointer down: the centroid is Offset.Unspecified (NaN).
        val before = 2.5f to Offset(120f, -80f)
        val after = ZoomMath.next(before.first, before.second, 1f, Offset.Zero, Offset.Unspecified, w, h)
        assertEquals(before, after)
        assertTrue(after.second.x.isFinite() && after.second.y.isFinite())
    }

    @Test
    fun nonFiniteInputsNeverPoisonTheOffset() {
        val s = 2f to Offset(10f, 10f)
        for ((zoom, pan) in listOf(Float.NaN to Offset.Zero, 1f to Offset(Float.NaN, 0f), Float.POSITIVE_INFINITY to Offset.Zero)) {
            assertEquals(s, ZoomMath.next(s.first, s.second, zoom, pan, Offset(500f, 900f), w, h))
        }
    }

    @Test
    fun pinchingStaysWithinOneToFiveTimesAndTheImageEdges() {
        var state = 1f to Offset.Zero
        repeat(40) { state = ZoomMath.next(state.first, state.second, 1.2f, Offset(30f, 30f), Offset(900f, 2000f), w, h) }
        assertEquals(ZoomMath.MAX_SCALE, state.first, 0f)
        assertTrue(state.second.x <= w * (ZoomMath.MAX_SCALE - 1) / 2f && state.second.y <= h * (ZoomMath.MAX_SCALE - 1) / 2f)
        repeat(60) { state = ZoomMath.next(state.first, state.second, 0.8f, Offset.Zero, Offset(540f, 1170f), w, h) }
        assertEquals(1f, state.first, 0f)
        assertEquals(Offset.Zero, state.second)
    }

    @Test
    fun theScreenIsSecureWhileAnyPhotoIsShown() {
        val calls = mutableListOf<Boolean>()
        val guard = ScreenshotGuard<String> { _, on -> calls += on }
        guard.acquire("w")          // first photo appears: secure on
        guard.acquire("w")          // a second one: nothing changes
        guard.release("w")          // one scrolls away: still secure
        assertEquals(listOf(true), calls)
        guard.release("w")          // the last one is gone: secure off
        assertEquals(listOf(true, false), calls)
        guard.release("w")          // an extra release is harmless
        assertEquals(listOf(true, false), calls)
        guard.acquire("w")
        assertEquals(listOf(true, false, true), calls)
    }

    @Test
    fun eachWindowIsCountedApartAndTheBackupWordsShareTheCount() {
        val calls = mutableListOf<Pair<String, Boolean>>()
        val guard = ScreenshotGuard<String> { w, on -> calls += w to on }
        guard.acquire("app")     // a photo on screen
        guard.acquire("dialog")  // a second window: secured too
        guard.acquire("app")     // the backup words screen opens
        guard.release("app")     // ...and closes: the photo still holds the app window
        assertEquals(listOf("app" to true, "dialog" to true), calls)
        guard.release("dialog")
        guard.release("app")
        assertEquals(listOf("app" to true, "dialog" to true, "dialog" to false, "app" to false), calls)
    }
}
