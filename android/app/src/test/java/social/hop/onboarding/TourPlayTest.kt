package social.hop.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.ui.onboarding.TourPlay
import social.hop.ui.onboarding.tourColors
import social.hop.ui.theme.HopPalette
import social.hop.ui.theme.ThemeMode

/** The theme tour on a made-up clock: [run] feeds it frames of [frame] ms, as the screen does. */
class TourPlayTest {
    private val themes = HopPalette.entries.size
    private val step = TourPlay.STEP_MS

    private fun TourPlay.run(ms: Long, frame: Long = 16): TourPlay {
        var p = this
        var left = ms
        while (left > 0) {
            val dt = minOf(frame, left)
            p = p.tick(dt)
            left -= dt
        }
        return p
    }

    private fun fresh() = TourPlay.start(themes, reducedMotion = false, screenReader = false)

    @Test
    fun eachThemeWipesInOverAboutSixHundredFiftyMilliseconds() {
        val p = fresh().run(step - 16)
        assertEquals(0, p.shown)
        assertEquals(1, p.incoming)
        assertTrue(p.wipe > 0.9f)
        assertEquals(1, p.run(16).shown)
    }

    @Test
    fun wipesChainWithNoPauseBetween() {
        // A frame that straddles the end of one wipe carries its overrun into the next.
        val p = fresh().tick(step - 10).tick(30)
        assertEquals(1, p.shown)
        assertEquals(20L, p.elapsed)
        // Uneven frames keep the same cadence: ten wipes in ten steps' time, to the frame.
        val q = fresh().run(10 * step, frame = 17)
        assertEquals(10, q.shown)
    }

    @Test
    fun theWholeTourTakesAboutTenSecondsThenEnds() {
        val almost = fresh().run(themes * step - 16)
        assertEquals(themes - 1, almost.shown)
        assertNull(almost.incoming)
        assertFalse(almost.ended)
        val done = almost.run(16)
        assertTrue(done.ended)
        assertFalse(done.playing)
        assertTrue(themes * step in 9_000L..10_500L)
    }

    @Test
    fun aTapPausesAndAnotherResumes() {
        val paused = fresh().run(300).togglePause()
        assertEquals(paused, paused.run(5_000))
        val resumed = paused.togglePause().run(step - 300)
        assertEquals(1, resumed.shown)
    }

    @Test
    fun nothingMovesWhileTheAppIsInTheBackground() {
        val away = fresh().run(300).away(true)
        assertEquals(away, away.run(60_000))
        assertEquals(1, away.away(false).run(step - 300).shown)
    }

    @Test
    fun aStallMovesOnlyOneTheme() {
        val p = fresh().tick(5_000)
        assertEquals(1, p.shown)
        assertTrue(p.elapsed < step)
    }

    @Test
    fun nextAndPreviousJumpAWholeThemeAndRestartTheWipe() {
        val p = fresh().run(300).next()
        assertEquals(1, p.shown)
        assertEquals(0L, p.elapsed)
        assertEquals(0, p.previous().shown)
        assertEquals(0, p.previous().previous().shown)
        // Next on the last theme ends the tour.
        assertTrue(TourPlay(themes, shown = themes - 1).next().ended)
    }

    @Test
    fun reducedMotionOrAScreenReaderMeansTheManualPager() {
        for ((reduced, reader) in listOf(true to false, false to true, true to true)) {
            val p = TourPlay.start(themes, reducedMotion = reduced, screenReader = reader)
            assertFalse(p.auto)
            assertEquals(p, p.run(30_000))
        }
        assertTrue(fresh().auto)
    }

    @Test
    fun lightOrDarkChangesOnlyThemesThatHaveBoth() {
        val systemLight = false
        // Hop has both: the toggle decides.
        assertTrue(tourColors(HopPalette.Hop, ThemeMode.Dark, systemLight).isDark)
        assertFalse(tourColors(HopPalette.Hop, ThemeMode.Light, systemLight).isDark)
        // Default: follow the phone.
        assertTrue(tourColors(HopPalette.Hop, ThemeMode.System, systemDark = true).isDark)
        // One mode only: the toggle is ignored.
        assertFalse(tourColors(HopPalette.GameBoy, ThemeMode.Dark, systemLight).isDark)
        assertTrue(tourColors(HopPalette.Terminal, ThemeMode.Light, systemLight).isDark)
    }
}
