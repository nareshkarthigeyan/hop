package social.hop.jam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.Jam
import social.hop.data.model.JamTrack
import social.hop.data.model.Profile

/** The queue's two sections: Up next (the current track and after) and Played (most recent first). */
class JamSectionsTest {
    private val alex = Profile(
        feed = "@alex", handle = "alex", generatedName = "Alex", displayName = "Alex", bio = null,
        avatarSeed = ByteArray(32), hop = 1, followingCount = 0, followersCount = 0, postsCount = 0,
        isMe = false, iFollow = true, followsMe = true, blocked = false,
    )
    private val tracks = (0..3).map { JamTrack(it, "video${it}xxxxx", "Song $it", "A", 100_000, alex) }

    private fun jam(current: Int?, playing: Boolean = true, positionMs: Long = 0) = Jam(
        room = "r", chat = "c", title = "", host = alex, amHost = true, members = listOf(alex),
        queue = tracks, current = current, playing = playing, positionMs = positionMs, atMs = 0, rev = 1, connected = true,
    )

    private fun ids(l: List<JamTrack>) = l.map { it.id }

    @Test
    fun nothingPlayedYet() {
        val j = jam(current = null, playing = false)
        assertEquals(listOf(0, 1, 2, 3), ids(j.upNext))
        assertTrue(j.played.isEmpty())
        assertTrue(j.idle)
    }

    @Test
    fun partWayThroughThePlayedAreMostRecentFirst() {
        val j = jam(current = 2)
        assertEquals(listOf(2, 3), ids(j.upNext))
        assertEquals(listOf(1, 0), ids(j.played))
        assertFalse(j.idle)
    }

    @Test
    fun aFinishedQueueIsAllPlayed() {
        val j = jam(current = 3, playing = false, positionMs = 100_000)
        assertTrue(j.finished)
        assertTrue(j.upNext.isEmpty())
        assertEquals(listOf(3, 2, 1, 0), ids(j.played))
        // Paused part-way through the last song is not finished.
        assertFalse(jam(current = 3, playing = false, positionMs = 40_000).finished)
    }
}
