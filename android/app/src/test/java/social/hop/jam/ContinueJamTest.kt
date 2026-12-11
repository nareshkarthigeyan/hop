package social.hop.jam

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.model.JamTrackInput

/**
 * #116 Continue in Jam end to end on the demo network: nothing without access or a confident
 * match, one card per session, and each choice doing what it says.
 */
class ContinueJamTest {
    private class Src(var np: NowPlaying?, var access: Boolean = true) : NowPlayingSource {
        val paused = ArrayList<String>()
        override fun hasAccess() = access
        override fun current() = np
        override fun pause(packageName: String) {
            paused += packageName
            np = np?.copy(playing = false)
        }
    }

    private class Setup(val b: FakeBackend, val m: JamManager, val c: ContinueJam, val src: Src, val searches: MutableList<String>, val job: Job)

    private val song = NowPlaying("com.spotify.music", "Spotify", "Get Lucky", "Daft Punk", 248_413, 60_000, 1_000_000L)
    private val results = listOf(
        FoundTrack("Daft Punk - Get Lucky (Official Video)", "DaftPunkVEVO", 369_000, "5NV6Rdv1a3I"),
        FoundTrack("Get Lucky (feat. Pharrell Williams and Nile Rodgers)", "Daft Punk - Topic", 248_000, "CCHdMIEGaaM"),
    )

    private fun TestScope.setup(np: NowPlaying? = song, access: Boolean = true, found: List<FoundTrack>? = results, enabled: Boolean = true): Setup {
        val d = StandardTestDispatcher(testScheduler)
        val b = FakeBackend({ 1_000_000L }, dispatcher = d, startOnboarded = true, activityDispatcher = d)
        val job = Job()
        val scope = CoroutineScope(d + job)
        val m = JamManager(b, scope, clock = { 1_000_000L })
        val src = Src(np, access)
        val searches = ArrayList<String>()
        val c = ContinueJam(m, b, src, scope, { 1_000_000L }, enabled = { enabled }, search = { q -> searches += q; found }, io = d)
        scope.launch { m.start() }
        advanceTimeBy(1_000)
        return Setup(b, m, c, src, searches, job)
    }

    private fun TestScope.settle() {
        advanceTimeBy(2_000)
        runCurrent()
    }

    @Test
    fun aConfidentMatchMakesTheCard() = runTest {
        val s = setup()
        s.c.check(); settle()
        val o = s.c.offer.value
        assertNotNull(o)
        assertEquals("CCHdMIEGaaM", o!!.video.videoId)
        assertEquals(ContinueOffer.Target.Start, o.target)
        assertEquals(listOf("Daft Punk Get Lucky"), s.searches)
        s.job.cancel()
    }

    @Test
    fun noAccessNoSettingNoMatchNoCard() = runTest {
        for (s in listOf(setup(access = false), setup(enabled = false), setup(found = results.take(1)), setup(found = null), setup(np = song.copy(playing = false)))) {
            s.c.check(); settle()
            assertNull(s.c.offer.value)
            s.job.cancel()
        }
    }

    @Test
    fun oncePerSessionAndAMatchIsLookedUpOnce() = runTest {
        val s = setup()
        s.c.check(); settle()
        s.c.dismiss()
        s.c.check(); settle()
        assertNull("not again this session", s.c.offer.value)
        s.src.np = song.copy(title = "Instant Crush", durationMs = 337_000)
        s.c.check(); settle()
        assertNull("not even for another song", s.c.offer.value)
        assertEquals(1, s.searches.size)
        s.job.cancel()
    }

    @Test
    fun theCardGoesWhenTheSongChanges() = runTest {
        val s = setup()
        s.c.check(); settle()
        assertNotNull(s.c.offer.value)
        s.src.np = song.copy(title = "Instant Crush")
        s.c.check(); settle()
        assertNull(s.c.offer.value)
        s.job.cancel()
    }

    @Test
    fun startWithThisSongPlaysItWhereTheOtherAppWasAndPausesIt() = runTest {
        val s = setup()
        s.c.check(); settle()
        s.c.startWithSong(); settle(); settle()
        val j = s.m.jam.value
        assertNotNull(j)
        assertTrue(j!!.personal)
        assertEquals("CCHdMIEGaaM", j.currentTrack?.videoId)
        assertEquals("Get Lucky", j.currentTrack?.title)
        assertTrue(j.playing)
        assertTrue("at the other app's moment", j.positionMs in 59_000..62_000)
        assertEquals(listOf("com.spotify.music"), s.src.paused)
        assertNull(s.c.offer.value)
        s.job.cancel()
    }

    @Test
    fun startAnEmptyJamLeavesTheOtherAppAlone() = runTest {
        val s = setup()
        s.c.check(); settle()
        s.c.startEmpty(); settle()
        assertTrue(s.m.jam.value!!.queue.isEmpty())
        assertTrue(s.src.paused.isEmpty())
        s.job.cancel()
    }

    @Test
    fun aFriendsJamIsOfferedToJoinAndTheSongGoesInTheQueue() = runTest {
        val s = setup()
        val maya = s.b.feedOf("maya")
        s.b.simulateFriendJam(maya, "Sunday", JamTrackInput("dQw4w9WgXcQ", "Never", "Rick", 213_000))
        settle()
        s.c.check(); settle()
        val t = s.c.offer.value!!.target
        assertTrue(t is ContinueOffer.Target.Join)
        assertEquals(maya, (t as ContinueOffer.Target.Join).jam.host.feed)
        s.c.joinAndAdd(); settle(); settle()
        val j = s.m.jam.value!!
        assertEquals(listOf("Never", "Get Lucky"), j.queue.map { it.title })
        assertEquals("Never", j.currentTrack?.title)
        assertTrue(s.src.paused.isEmpty())
        s.job.cancel()
    }

    @Test
    fun inMyJamAlreadyItAdds() = runTest {
        val s = setup()
        s.b.jamStartPersonal("Mine", friendsCanJoin = true, showToFriends = true)
        settle()
        s.c.check(); settle()
        assertEquals(ContinueOffer.Target.Mine(true), s.c.offer.value!!.target)
        s.c.addToMine(); settle()
        assertEquals(listOf("Get Lucky"), s.m.jam.value!!.queue.map { it.title })
        s.job.cancel()
    }

    @Test
    fun theWords() {
        val o = ContinueOffer(song, results[1], ContinueOffer.Target.Start)
        assertEquals(Triple("Noticed you're playing ", "Get Lucky", ""), ContinueCopy.headline(o))
        assertEquals("Keep it going on Hop with friends?", ContinueCopy.nudge(o))
        assertEquals("Jam it", ContinueCopy.primary(o))
        assertEquals("Noticed you're playing Get Lucky. Keep it going on Hop with friends?", ContinueCopy.spoken(o))
        assertEquals("From Spotify · plays from YouTube · 4:08", ContinueCopy.source(o))
        assertEquals("1:02:03", ContinueCopy.clock(3_723_000))

        val maya = social.hop.ui.TestData.person("maya", "Maya Fern")
        val live = social.hop.data.model.LiveJam("r", "Sunday", "", listOf(maya), maya, social.hop.data.model.LiveJamKind.Personal, "", null, maya.feed)
        val join = o.copy(target = ContinueOffer.Target.Join(live))
        assertEquals(Triple("", "Maya's", " Jam is on"), ContinueCopy.headline(join))
        assertEquals("Add Get Lucky and join?", ContinueCopy.nudge(join))
        assertEquals("Join", ContinueCopy.primary(join))
        val mine = o.copy(target = ContinueOffer.Target.Mine(true))
        assertEquals("Add it to your Jam?", ContinueCopy.nudge(mine))
        assertEquals("Add", ContinueCopy.primary(mine))

        // A long title is cut short inside a sentence.
        val long = join.copy(playing = song.copy(title = "Bohemian Rhapsody - Remastered 2011 (Live at Wembley)"))
        assertEquals("Add Bohemian Rhapsody and join?", ContinueCopy.nudge(long))
        assertTrue(ContinueCopy.short("A".repeat(60)).length <= ContinueCopy.SHORT_MAX)

        val all = listOf(o, join, mine).flatMap { listOf(ContinueCopy.nudge(it), ContinueCopy.primary(it), ContinueCopy.spoken(it), ContinueCopy.source(it)) } + listOf(
            ContinueCopy.START_WITH_SONG, ContinueCopy.START_EMPTY, ContinueCopy.JOIN_ADD, ContinueCopy.JOIN_PLAY,
            ContinueCopy.JUST_JOIN, ContinueCopy.ADD, ContinueCopy.PLAY_NOW, ContinueCopy.NOT_NOW,
        )
        assertFalse(all.any { '!' in it })
    }
}
