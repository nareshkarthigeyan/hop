package social.hop.jam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.JamCommand
import social.hop.data.model.JamTrackInput

class JamQueueTest {
    private fun t(n: Int) = JamTrackInput("video${n}xxxxx", "Song $n", "Artist", 200_000)
    private fun queue(vararg n: Int) = JamQueue().apply(JamCommand.Add(n.map(::t)), "a", 0)

    @Test
    fun addingToAnIdleRoomStartsIt() {
        val q = queue(1, 2, 3)
        assertEquals(listOf(0, 1, 2), q.tracks.map { it.id })
        assertEquals(0, q.current)
        assertTrue(q.playing)
        assertEquals(1, q.rev)
    }

    @Test
    fun playNextGoesAfterTheCurrentTrack() {
        val q = queue(1, 2).apply(JamCommand.Add(listOf(t(3)), playNext = true), "b", 10)
        assertEquals(listOf("Song 1", "Song 3", "Song 2"), q.tracks.map { it.title })
        assertEquals("b", q.tracks[1].addedBy)
        assertEquals(0, q.current)
    }

    @Test
    fun badVideosAreDropped() {
        val q = JamQueue().apply(JamCommand.Add(listOf(JamTrackInput("nope", "x", "y"))), "a", 0)
        assertTrue(q.tracks.isEmpty())
        assertEquals(0, q.rev)
    }

    @Test
    fun reorderKeepsIdsAndTheCurrentTrack() {
        val q = queue(1, 2, 3).apply(JamCommand.Move(0, 2), "a", 5)
        assertEquals(listOf(1, 2, 0), q.tracks.map { it.id })
        assertEquals(0, q.current)
        assertEquals(2, q.currentIndex)
        // Out of range clamps; unknown ids change nothing.
        assertEquals(listOf(0, 1, 2), q.apply(JamCommand.Move(0, -4), "a", 6).tracks.map { it.id })
        assertSame(q, q.apply(JamCommand.Move(42, 0), "a", 6))
    }

    @Test
    fun removingTheCurrentTrackMovesOnOrStops() {
        val q = queue(1, 2).apply(JamCommand.Remove(0), "a", 100)
        assertEquals(1, q.current)
        assertTrue(q.playing)
        assertEquals(0, q.positionMs)
        val last = q.apply(JamCommand.Remove(1), "a", 200)
        assertNull(last.current)
        assertFalse(last.playing)
        assertTrue(last.tracks.isEmpty())
    }

    @Test
    fun pauseSeekPlayFollowTheTimeline() {
        val q = queue(1)
        val paused = q.apply(JamCommand.Pause, "a", 30_000)
        assertFalse(paused.playing)
        assertEquals(30_000, paused.positionMs)
        assertEquals(30_000, paused.positionAt(90_000))
        val seeked = paused.apply(JamCommand.Seek(500_000), "a", 31_000)
        assertEquals(200_000, seeked.positionMs) // clamped to the track
        val playing = seeked.apply(JamCommand.Seek(10_000), "a", 40_000).apply(JamCommand.Play, "a", 41_000)
        assertEquals(15_000, playing.positionAt(46_000))
        assertSame(playing, playing.apply(JamCommand.Play, "a", 50_000))
    }

    @Test
    fun nextPrevAndEnded() {
        val q = queue(1, 2, 3)
        val two = q.apply(JamCommand.Next, "a", 1_000)
        assertEquals(1, two.current)
        // Early in a track, Prev goes back; later it restarts.
        assertEquals(0, two.apply(JamCommand.Prev, "a", 2_000).current)
        val late = two.apply(JamCommand.Prev, "a", 10_000)
        assertEquals(1, late.current)
        assertEquals(0, late.positionMs)
        // Every player reports the end; it counts once.
        val three = two.apply(JamCommand.Ended(1), "a", 3_000)
        assertEquals(2, three.current)
        assertSame(three, three.apply(JamCommand.Ended(1), "b", 3_001))
        val done = three.apply(JamCommand.Ended(2), "a", 4_000)
        assertEquals(2, done.current)
        assertFalse(done.playing)
        assertTrue(done.finished)
        assertEquals(200_000, done.positionMs)
    }

    @Test
    fun shuffleReordersOnlyWhatComesNext() {
        val q = queue(0, 1, 2, 3, 4).apply(JamCommand.Select(1), "a", 1_000)
        val s = q.apply(JamCommand.Shuffle(listOf(4, 99, 0, 2)), "a", 2_000)
        assertEquals(listOf(0, 1, 4, 2, 3), s.tracks.map { it.id })
        assertEquals(1, s.current)
        assertTrue(s.playing)
        assertEquals(q.rev + 1, s.rev)
        assertEquals("same order: no change", s, s.apply(JamCommand.Shuffle(listOf(4, 2, 3)), "a", 3_000))
    }

    @Test
    fun addingToAFinishedQueuePlaysItForWhoeverControls() {
        val done = queue(1).apply(JamCommand.Ended(0), "a", 200_000)
        assertTrue(done.finished)
        // Without control it only queues.
        val queued = done.apply(JamCommand.Add(listOf(t(2))), "b", 210_000, controls = false)
        assertEquals(0, queued.current)
        assertFalse(queued.playing)
        // With control (Add or Play next) it plays the new track from its start.
        val next = done.apply(JamCommand.Add(listOf(t(3)), playNext = true), "a", 220_000)
        assertEquals(1, next.current)
        assertTrue(next.playing)
        assertEquals(0, next.positionAt(220_000))
        // An empty room: without control nothing starts.
        val idle = JamQueue().apply(JamCommand.Add(listOf(t(4))), "b", 0, controls = false)
        assertNull(idle.current)
        // Play after the end plays the last track again; paused part-way, adding only queues.
        val again = done.apply(JamCommand.Play, "a", 230_000)
        assertTrue(again.playing)
        assertEquals(0, again.positionAt(230_000))
        val paused = again.apply(JamCommand.Pause, "a", 240_000).apply(JamCommand.Add(listOf(t(5))), "a", 250_000)
        assertFalse(paused.playing)
        assertEquals(0, paused.current)
        // A link of unknown length learns it when it ends: the queue is finished.
        val unknown = JamQueue().apply(JamCommand.Add(listOf(JamTrackInput("videoUxxxxx", "U", "A", 0))), "a", 1_000)
        val over = unknown.apply(JamCommand.Ended(0), "a", 181_000)
        assertEquals(180_000, over.tracks[0].durationMs)
        assertTrue(over.finished)
    }

    @Test
    fun selectPlaysThatTrack() {
        val q = queue(1, 2, 3).apply(JamCommand.Pause, "a", 5).apply(JamCommand.Select(2), "a", 6)
        assertEquals(2, q.current)
        assertTrue(q.playing)
    }

    @Test
    fun theQueueHasACap() {
        val many = (0 until 5_300).map { JamTrackInput("v%010d".format(it), "s$it", "") }
        assertEquals(social.hop.data.model.JamLimits.QUEUE_MAX, JamQueue().apply(JamCommand.Add(many), "a", 0).tracks.size)
    }

    @Test
    fun clearKeepsOnlyTheCurrentTrack() {
        val q = queue(1, 2, 3, 4).apply(JamCommand.Next, "a", 5)
        val cleared = q.apply(JamCommand.Clear, "a", 6)
        assertEquals(listOf("Song 2"), cleared.tracks.map { it.title })
        assertEquals(q.current, cleared.current)
        assertTrue(cleared.playing)
        assertSame(cleared, cleared.apply(JamCommand.Clear, "a", 7))
        val idle = q.copy(current = null, playing = false).apply(JamCommand.Clear, "a", 8)
        assertTrue(idle.tracks.isEmpty())
    }
}

class JamClockTest {
    @Test
    fun expectedPosition() {
        assertEquals(15_000, JamClock.expected(10_000, 1_000, playing = true, nowMs = 6_000))
        assertEquals(10_000, JamClock.expected(10_000, 1_000, playing = false, nowMs = 6_000))
        // Clocks a little behind the host never go backwards.
        assertEquals(10_000, JamClock.expected(10_000, 9_000, playing = true, nowMs = 8_000))
        assertEquals(12_000, JamClock.expected(10_000, 0, playing = true, nowMs = 60_000, durationMs = 12_000))
    }

    @Test
    fun correctionOnlyBeyondTheThreshold() {
        assertNull(JamClock.correction(10_000, 11_400))
        assertNull(JamClock.correction(10_000, 8_500))
        assertEquals(11_600L, JamClock.correction(10_000, 11_600))
        assertEquals(8_400L, JamClock.correction(10_000, 8_400))
    }

    @Test
    fun aSongOfUnknownLengthIsNeverSentPastTheEndThePlayerFound() {
        // The room's clock runs on past the end of a song whose length it doesn't know, and
        // YouTube starts a video over when sent past its end: it would never end.
        assertEquals("near its end, to play out", 18_000L, JamClock.correction(500, 270_000, endMs = 19_000))
        assertNull("playing out its last second", JamClock.correction(18_500, 270_000, endMs = 19_000))
        assertEquals("within it, as before", 9_000L, JamClock.correction(500, 9_000, endMs = 19_000))
        assertEquals("no end known yet", 270_000L, JamClock.correction(500, 270_000))
    }
}
