package social.hop.jam

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.model.JamCommand
import social.hop.data.model.JamTrackInput

/** The manager adding playlists in the background, swipe-away with undo, and Clear (demo mode). */
class JamImportTest {
    private fun page(name: String) = javaClass.classLoader!!.getResource("jam/$name")!!.readText()

    private class Setup(val b: FakeBackend, val m: JamManager, val said: MutableList<String>, val job: Job)

    /** I host a Jam (with [tracks] in it) and a manager whose resolver reads the saved pages. */
    private fun TestScope.setup(tracks: Int = 0, post: (String, String) -> String? = { _, body -> continuation(body) }): Setup {
        val d = StandardTestDispatcher(testScheduler)
        val b = FakeBackend({ 1_000_000L }, dispatcher = d, startOnboarded = true, activityDispatcher = d)
        val job = Job()
        val scope = CoroutineScope(d + job)
        val resolver = JamResolver(
            fetch = { url ->
                when {
                    url.contains("/playlist?list=") -> page("yt_playlist_long.html")
                    url.startsWith("https://open.spotify.com/embed/") -> page("spotify_playlist.html")
                    url.startsWith("https://www.youtube.com/results?") -> if (url.contains("Housewife")) "<html></html>" else page("yt_search.html")
                    else -> null
                }
            },
            post = post,
            io = d,
        )
        val m = JamManager(b, scope, clock = { 1_000_000L }, resolver = resolver)
        val said = ArrayList<String>()
        scope.launch { m.messages.collect { said += it } }
        scope.launch {
            b.jamStart(b.feedOf("maya"), "Friday")
            if (tracks > 0) b.jamCommand(JamCommand.Add((1..tracks).map { JamTrackInput("video%06d".format(it), "Song $it", "") }))
            m.start()
        }
        advanceTimeBy(1_000)
        return Setup(b, m, said, job)
    }

    private fun continuation(body: String): String? = when (org.json.JSONObject(body).optString("continuation")) {
        "TOKEN-PAGE-2" -> page("yt_playlist_continuation_2.json")
        "TOKEN-PAGE-3" -> page("yt_playlist_continuation_3.json")
        else -> null
    }

    private val playlist = JamSource.YouTubePlaylist("PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI")

    @Test
    fun aWholePlaylistGoesInInTheBackground() = runTest {
        val s = setup()
        assertTrue(s.m.import(playlist, playNext = false))
        assertNotNull(s.m.import.value)
        assertFalse("one at a time", s.m.import(playlist, playNext = false))
        advanceTimeBy(5_000)
        val q = s.b.jamCurrent()!!
        assertEquals(listOf("fOT0BUpITw8", "NFvDHYMzj9U", "8c7KOGxeY3w", "1STyaZA7-BY", "Ke9A6XV2H38", "_db-mfu8y1k", "23v1sAktHkc"), q.queue.map { it.videoId })
        // Nothing left to show: a snackbar says it.
        assertNull(s.m.import.value)
        assertTrue(s.said.toString(), s.said.any { it.startsWith("Added 7 from “") })
        s.job.cancel()
    }

    @Test
    fun spotifyProgressAndWhatWasNotFoundStayOnTheCard() = runTest {
        val s = setup()
        val lines = ArrayList<String>()
        backgroundScope.launch(StandardTestDispatcher(testScheduler)) { s.m.import.collect { it?.let { i -> lines += i.line } } }
        assertTrue(s.m.import(JamSource.Spotify("playlist", "37i9dQZF1DXcBWIGoYBM5M"), playNext = false))
        advanceTimeBy(5_000)
        val done = s.m.import.value!!
        assertTrue(done.finished)
        assertEquals(4, done.added)
        assertEquals(listOf("Housewife"), done.unmatched.map { it.title })
        assertEquals("Added 4 from “Today’s Top Hits”", done.line)
        assertTrue(lines.toString(), lines.any { it.matches(Regex("Adding \\d of 5")) })
        assertEquals(4, s.b.jamCurrent()!!.queue.size)
        s.m.dismissImport()
        assertNull(s.m.import.value)
        s.job.cancel()
    }

    @Test
    fun playNextKeepsThePlaylistInOrderAfterTheCurrentSong() = runTest {
        val s = setup(tracks = 2)
        assertTrue(s.m.import(playlist, playNext = true))
        advanceTimeBy(5_000)
        val titles = s.b.jamCurrent()!!.queue.map { it.videoId }
        assertEquals("video000001", titles[0])
        assertEquals(listOf("fOT0BUpITw8", "NFvDHYMzj9U", "8c7KOGxeY3w", "1STyaZA7-BY", "Ke9A6XV2H38", "_db-mfu8y1k", "23v1sAktHkc"), titles.subList(1, 8))
        assertEquals("video000002", titles.last())
        s.job.cancel()
    }

    @Test
    fun aPlaylistThatWontLoadSaysSo() = runTest {
        val s = setup()
        s.m.import(JamSource.AppleMusic("https://music.apple.com/us/album/x/1", null), playNext = false)
        advanceTimeBy(2_000)
        assertEquals("Couldn't open that Apple Music link", s.m.import.value!!.error)
        assertEquals("Couldn't open that Apple Music link", s.m.import.value!!.line)
        s.job.cancel()
    }

    @Test
    fun aSwipedAwaySongCanBePutBack() = runTest {
        val s = setup(tracks = 3)
        val t = s.m.jam.value!!.queue[1]
        s.m.removeWithUndo(t)
        assertEquals(setOf(t.id), s.m.removing.value)
        assertEquals(t.id, s.m.undo.value!!.track.id)
        advanceTimeBy(1_000)
        s.m.undoRemove()
        assertTrue(s.m.removing.value.isEmpty())
        advanceTimeBy(JamManager.UNDO_MS * 2)
        assertEquals("undone: nothing was sent", 3, s.b.jamCurrent()!!.queue.size)
        // Not undone: it goes for everyone after the undo time.
        s.m.removeWithUndo(t)
        advanceTimeBy(JamManager.UNDO_MS - 100)
        assertEquals(3, s.b.jamCurrent()!!.queue.size)
        advanceTimeBy(10_000)
        assertEquals(2, s.b.jamCurrent()!!.queue.size)
        assertNull(s.m.undo.value)
        assertTrue(s.m.removing.value.isEmpty())
        s.job.cancel()
    }

    @Test
    fun clearKeepsThePlayingSong() = runTest {
        val s = setup(tracks = 4)
        val playing = s.m.jam.value!!.current
        s.m.clearQueue()
        advanceTimeBy(1_000)
        // Hidden at once, sent after the undo time.
        assertEquals(3, s.m.removing.value.size)
        assertEquals(4, s.b.jamCurrent()!!.queue.size)
        advanceTimeBy(JamManager.UNDO_MS)
        val j = s.b.jamCurrent()!!
        assertEquals(listOf(playing), j.queue.map { it.id })
        assertTrue(j.playing)
        s.job.cancel()
    }

    @Test
    fun aClearCanBeUndone() = runTest {
        val s = setup(tracks = 4)
        s.m.clearQueue()
        advanceTimeBy(1_000)
        assertTrue(s.m.undo.value!!.cleared)
        assertEquals("Cleared 3 from the queue", s.m.undo.value!!.text)
        s.m.undoRemove()
        assertTrue(s.m.removing.value.isEmpty())
        advanceTimeBy(JamManager.UNDO_MS * 2)
        assertEquals("undone: nothing was sent", 4, s.b.jamCurrent()!!.queue.size)
        s.job.cancel()
    }

    @Test
    fun songsAddedWhileAClearWaitsStay() = runTest {
        val s = setup(tracks = 3)
        s.m.clearQueue()
        advanceTimeBy(500)
        s.b.jamCommand(JamCommand.Add(listOf(JamTrackInput("videoNEW001", "New", ""))))
        advanceTimeBy(JamManager.UNDO_MS + 1_000)
        val j = s.b.jamCurrent()!!
        assertEquals(listOf("Song 1", "New"), j.queue.map { it.title })
        s.job.cancel()
    }

    @Test
    fun shuffleTurnsOffBackToTheOldOrder() = runTest {
        val s = setup(tracks = 6)
        val before = s.b.jamCurrent()!!.queue.map { it.id }
        s.m.toggleShuffle(kotlin.random.Random(7))
        advanceTimeBy(1_000)
        assertTrue(s.m.jam.value!!.shuffle)
        val shuffled = s.b.jamCurrent()!!.queue.map { it.id }
        assertEquals("the current song stays first", before.first(), shuffled.first())
        assertTrue(shuffled != before)
        // A song added while shuffled stays at the end when shuffle goes off.
        s.b.jamCommand(JamCommand.Add(listOf(JamTrackInput("videoNEW001", "New", ""))))
        advanceTimeBy(1_000)
        s.m.toggleShuffle()
        advanceTimeBy(1_000)
        assertFalse(s.m.jam.value!!.shuffle)
        val after = s.b.jamCurrent()!!.queue
        assertEquals(before, after.dropLast(1).map { it.id })
        assertEquals("New", after.last().title)
        s.job.cancel()
    }

    @Test
    fun playingASongFurtherDownKeepsTheSkippedOnesUpNext() = runTest {
        val s = setup(tracks = 5)
        val j = s.m.jam.value!!
        s.m.playNow(j.queue[3])
        advanceTimeBy(1_000)
        val now = s.b.jamCurrent()!!
        assertEquals("Song 4", now.currentTrack!!.title)
        assertEquals(listOf("Song 1"), now.played.map { it.title })
        assertEquals(listOf("Song 4", "Song 2", "Song 3", "Song 5"), now.upNext.map { it.title })
        s.job.cancel()
    }
}
