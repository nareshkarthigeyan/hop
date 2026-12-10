package social.hop.jam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The Jam player's shuffle, queue jumps, tempo lookup and sheet motion rules. */
class JamPlayerLogicTest {
    @Test
    fun shuffleNeverKeepsTheSameOrder() {
        val order = listOf(1, 2)
        repeat(20) { assertNotEquals(order, JamShuffle.shuffled(order, Random(it))) }
        assertEquals(listOf(5), JamShuffle.shuffled(listOf(5)))
    }

    @Test
    fun restoreKeepsNewSongsAtTheEndAndSkipsGoneOnes() {
        // Was 1..5; 3 was removed and 9 added while shuffled.
        assertEquals(listOf(1, 2, 4, 5, 9), JamShuffle.restoreOrder(listOf(4, 9, 1, 5, 2), listOf(1, 2, 3, 4, 5)))
    }

    @Test
    fun theNextSongStaysWhenItIsAboutToStart() {
        assertEquals(1, JamShuffle.pinned(positionMs = 177_000, durationMs = 180_000, playing = true))
        assertEquals(0, JamShuffle.pinned(positionMs = 60_000, durationMs = 180_000, playing = true))
        assertEquals(0, JamShuffle.pinned(positionMs = 177_000, durationMs = 180_000, playing = false))
        assertEquals(0, JamShuffle.pinned(positionMs = 0, durationMs = 0, playing = true))
    }

    @Test
    fun aJumpPassesOverTheSongsInBetween() {
        assertEquals(2 until 4, JamQueueHistory.skippedByJump(1, 4))
        assertNull(JamQueueHistory.skippedByJump(1, 2))
        assertNull(JamQueueHistory.skippedByJump(3, 1))
        assertNull(JamQueueHistory.skippedByJump(-1, 3))
    }

    @Test
    fun tempoQueryDropsYouTubeExtras() {
        assertEquals("Daft Punk Get Lucky", JamTempo.query("Get Lucky (Official Video)", "Daft Punk - Topic"))
        assertEquals("Adele - Hello", JamTempo.query("Adele - Hello [Official Music Video]", "AdeleVEVO".removeSuffix("VEVO")))
        assertEquals("Song", JamTempo.query("Song ft. Someone", ""))
        assertNull(JamTempo.query("(Official Video)", "x"))
    }

    @Test
    fun tempoAnswersAreRead() {
        assertEquals(3135556L, JamTempo.firstTrackId("""{"data":[{"id":3135556,"title":"Harder"}],"total":1}"""))
        assertNull(JamTempo.firstTrackId("""{"data":[],"total":0}"""))
        assertNull(JamTempo.firstTrackId("not json"))
        assertEquals(123, JamTempo.trackBpm("""{"id":1,"bpm":123.4}"""))
        assertEquals("very fast is halved", 87, JamTempo.trackBpm("""{"bpm":174}"""))
        assertNull("0 means unknown", JamTempo.trackBpm("""{"bpm":0}"""))
        assertNull(JamTempo.trackBpm("""{"id":1}"""))
    }

    @Test
    fun tempoIsLookedUpOncePerTrack() = kotlinx.coroutines.test.runTest {
        val asked = ArrayList<String>()
        val t = JamTempo(
            fetch = { url ->
                asked += url
                if (url.contains("/search")) """{"data":[{"id":42}]}""" else """{"bpm":0}"""
            },
            io = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
        )
        assertNull(t.bpm("vid", "Song", "Artist"))
        assertNull(t.bpm("vid", "Song", "Artist"))
        assertEquals(2, asked.size)
        assertTrue(asked[0].startsWith("https://api.deezer.com/search?"))
        assertTrue(asked[0].contains("Artist+Song"))
        assertEquals("https://api.deezer.com/track/42", asked[1])
    }

    @Test
    fun theSheetFollowsBitChordsReleaseRules() {
        val fling = 1_000f
        // Slow: where the finger left it.
        assertTrue(social.hop.ui.jam.JamSheetMotion.closes(held = 600f, travel = 1_000f, velocity = 0f, flingVelocity = fling))
        assertFalse(social.hop.ui.jam.JamSheetMotion.closes(held = 400f, travel = 1_000f, velocity = 0f, flingVelocity = fling))
        // A flick decides on its own.
        assertTrue(social.hop.ui.jam.JamSheetMotion.closes(held = 50f, travel = 1_000f, velocity = 1_500f, flingVelocity = fling))
        assertFalse(social.hop.ui.jam.JamSheetMotion.closes(held = 900f, travel = 1_000f, velocity = -1_500f, flingVelocity = fling))
        // A drawer: height 1000, resting half open at 400 below full.
        val m = social.hop.ui.jam.JamSheetMotion
        assertEquals(0f, m.drawerDetent(at = 150f, half = 400f, height = 1_000f, velocity = 0f, flingVelocity = fling))
        assertEquals(400f, m.drawerDetent(at = 300f, half = 400f, height = 1_000f, velocity = 0f, flingVelocity = fling))
        assertEquals(400f, m.drawerDetent(at = 500f, half = 400f, height = 1_000f, velocity = 0f, flingVelocity = fling))
        assertNull("a quarter of the half-open drawer below half", m.drawerDetent(at = 560f, half = 400f, height = 1_000f, velocity = 0f, flingVelocity = fling))
        // A flick moves one step: up to full, down from full to half, down from half away.
        assertEquals(0f, m.drawerDetent(at = 400f, half = 400f, height = 1_000f, velocity = -1_200f, flingVelocity = fling))
        assertEquals(400f, m.drawerDetent(at = 50f, half = 400f, height = 1_000f, velocity = 1_200f, flingVelocity = fling))
        assertNull(m.drawerDetent(at = 410f, half = 400f, height = 1_000f, velocity = 1_200f, flingVelocity = fling))
    }
}
