package social.hop.jam

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.HopBackend
import social.hop.data.fake.FakeBackend
import social.hop.data.model.HopEvent
import social.hop.data.model.Jam
import social.hop.data.model.JamAction
import social.hop.data.model.JamChatLine
import social.hop.data.model.JamCommand
import social.hop.data.model.JamControlMode
import social.hop.data.model.JamTrack
import social.hop.data.model.JamTrackInput
import social.hop.data.model.Profile
import social.hop.ui.TestData

/** #125: Keep it going: who adds, when, never while paused; the switch in the room's chat. */
class JamKeepGoingTest {
    private val me = TestData.person("me", "You", hop = 0)
    private val maya = TestData.person("maya", "Maya", hop = 1)

    private fun track(id: Int, by: Profile = me) = JamTrack(id, "video%06d".format(id), "Song $id", "Artist", 200_000, by)

    private fun jam(
        tracks: Int = 3,
        current: Int? = 3,
        playing: Boolean = true,
        amHost: Boolean = true,
        members: List<Profile> = listOf(me, maya),
        connected: Boolean = true,
        keepGoing: Boolean = true,
    ) = Jam(
        room = "room1", chat = "", title = "Jam", host = if (amHost) me else maya, amHost = amHost,
        members = members, queue = (1..tracks).map { track(it) }, current = current, playing = playing,
        positionMs = 0, atMs = 0, rev = 1, connected = connected, keepGoing = keepGoing,
    )

    @Test
    fun onlyTheActingPhoneAddsWhenTheLastSongPlays() {
        assertTrue(JamKeepGoing.shouldAdd(jam(), removing = emptySet(), listeningHere = true))
        // Off, or not the room's acting phone (the host): never.
        assertFalse(JamKeepGoing.shouldAdd(jam(keepGoing = false), removing = emptySet(), listeningHere = true))
        assertFalse(JamKeepGoing.shouldAdd(jam(amHost = false), removing = emptySet(), listeningHere = true))
        // More than one song left: not yet.
        assertFalse(JamKeepGoing.shouldAdd(jam(current = 2), removing = emptySet(), listeningHere = true))
        // ...unless the one after it was swiped away here.
        assertTrue(JamKeepGoing.shouldAdd(jam(current = 2), removing = setOf(3), listeningHere = true))
    }

    @Test
    fun neverWhilePausedStoppedOrUnheard() {
        assertFalse(JamKeepGoing.shouldAdd(jam(playing = false), removing = emptySet(), listeningHere = true))
        assertFalse(JamKeepGoing.shouldAdd(jam(current = null), removing = emptySet(), listeningHere = true))
        assertFalse(JamKeepGoing.shouldAdd(jam(tracks = 0, current = null), removing = emptySet(), listeningHere = true))
        assertFalse(JamKeepGoing.shouldAdd(jam(connected = false), removing = emptySet(), listeningHere = true))
        // Alone in the room with the player held back here: nobody listens.
        assertFalse(JamKeepGoing.shouldAdd(jam(members = listOf(me)), removing = emptySet(), listeningHere = false))
        assertTrue(JamKeepGoing.shouldAdd(jam(members = listOf(me)), removing = emptySet(), listeningHere = true))
        // Someone else is in: they may be listening.
        assertTrue(JamKeepGoing.shouldAdd(jam(), removing = emptySet(), listeningHere = false))
        // Played to the end (the phone that would have added was gone): it adds, which starts it again.
        val finished = jam(playing = false).copy(positionMs = 200_000)
        assertTrue(finished.finished)
        assertTrue(JamKeepGoing.shouldAdd(finished, removing = emptySet(), listeningHere = true))
        assertFalse(JamKeepGoing.shouldAdd(finished.copy(keepGoing = false), removing = emptySet(), listeningHere = true))
    }

    @Test
    fun aSwitchLineFromA091PhoneIsPutIntoTheRoomByItsActingPhone() {
        val line = { by: Profile, on: Boolean -> JamChatLine(1, by, by.isMe, JamKeepGoing.line(on), 1) }
        val hosting = jam(keepGoing = false)
        // Maya (0.9.1) turned it on: the acting phone puts it into the room.
        assertTrue(JamKeepGoing.fold(hosting, line(maya, true), on = true))
        // Only the acting phone, only when it says otherwise than the room, never my own line.
        assertFalse(JamKeepGoing.fold(hosting.copy(amHost = false), line(maya, true), on = true))
        assertFalse(JamKeepGoing.fold(hosting, line(maya, false), on = false))
        assertFalse(JamKeepGoing.fold(hosting, line(me, true), on = true))
        // Only from someone who may control the player (I host, so only I may here).
        assertFalse(JamKeepGoing.fold(hosting.copy(control = JamControlMode.HostOnly), line(maya, true), on = true))
        val kenji = TestData.person("kenji", "Kenji", hop = 1)
        val chosen = hosting.copy(control = JamControlMode.Chosen, controllers = listOf(kenji.feed))
        assertFalse(JamKeepGoing.fold(chosen, line(maya, true), on = true))
        assertTrue(JamKeepGoing.fold(chosen, line(kenji, true), on = true))
    }

    @Test
    fun aLateEchoOfAQuickOnThenOffDoesntTurnItBackOn() = runTest {
        val d = StandardTestDispatcher(testScheduler)
        val fake = FakeBackend({ 1_000_000L }, dispatcher = d, startOnboarded = true, activityDispatcher = d)
        val late = MutableSharedFlow<HopEvent>(extraBufferCapacity = 8)
        val b = object : HopBackend by fake {
            override val events: Flow<HopEvent> = merge(fake.events, late)
        }
        val job = Job()
        val m = JamManager(b, CoroutineScope(d + job), clock = { 1_000_000L })
        fake.jamStart(fake.feedOf("maya"), "Friday")
        m.start()
        advanceTimeBy(500)
        // Maya (this app) turns it on and straight off again: through the room (I host), each
        // switch followed by its line for 0.9.1 phones.
        fun did(kind: String) = HopEvent.JamAction(JamAction(maya, false, kind, null, 0, 0))
        fake.jamCommand(JamCommand.SetKeepGoing(true))
        late.emit(did("keep_going_on"))
        fake.jamCommand(JamCommand.SetKeepGoing(false))
        late.emit(did("keep_going_off"))
        advanceTimeBy(500)
        // Her "on" line reaches me only now, after the room is off again.
        late.emit(HopEvent.JamChat(JamChatLine(7, maya, false, JamKeepGoing.line(true), 1_000_000L)))
        advanceTimeBy(500)
        assertFalse("Maya turned it off", fake.jamCurrent()!!.keepGoing)
        job.cancel()
    }

    @Test
    fun suggestionsCarryAnInvisibleMark() {
        val t = JamKeepGoing.mark(JamTrackInput("kJQP7kiw5Fk", "Despacito", "A".repeat(60), 1))
        assertEquals(60, t.artist.length)
        assertTrue(JamKeepGoing.isSuggested(JamTrack(1, t.videoId, t.title, t.artist, 1, me)))
        assertEquals("A".repeat(59), JamKeepGoing.clean(t.artist))
        assertFalse(JamKeepGoing.isSuggested(track(1)))
        assertEquals(null, JamKeepGoing.switchOf("Keep it going"))
    }

    // ---- with the demo network ----

    private class Setup(val b: FakeBackend, val m: JamManager, val asked: MutableList<String>, val job: Job)

    /** I host a Jam with [tracks]; YouTube's radio answers with [radio] for any seed. */
    private fun TestScope.setup(tracks: Int, radio: List<JamTrackInput>?, listening: Boolean = true): Setup {
        val d = StandardTestDispatcher(testScheduler)
        val b = FakeBackend({ 1_000_000L }, dispatcher = d, startOnboarded = true, activityDispatcher = d)
        val job = Job()
        val scope = CoroutineScope(d + job)
        val m = JamManager(b, scope, clock = { 1_000_000L })
        val asked = ArrayList<String>()
        val answers = object {
            fun post(url: String, body: String): String? {
                asked += org.json.JSONObject(body).getString("videoId")
                return radio?.let { r -> radioJson(org.json.JSONObject(body).getString("videoId"), r) }
            }
        }
        val auto = JamAutoplay(m, JamRadio(answers::post, clock = { 1_000_000L }, io = d), scope) { listening }
        scope.launch {
            b.jamStart(b.feedOf("maya"), "Friday")
            if (tracks > 0) b.jamCommand(JamCommand.Add((1..tracks).map { JamTrackInput("video%06d".format(it), "Song $it", "", 200_000) }))
            m.start()
            auto.start()
        }
        advanceTimeBy(1_000)
        return Setup(b, m, asked, job)
    }

    /** A YouTube Music radio answer: the seed (a song), then [rows]. */
    private fun radioJson(seed: String, rows: List<JamTrackInput>): String {
        fun row(id: String, title: String) = org.json.JSONObject()
            .put("playlistPanelVideoRenderer", org.json.JSONObject()
                .put("videoId", id)
                .put("title", org.json.JSONObject().put("runs", org.json.JSONArray().put(org.json.JSONObject().put("text", title))))
                .put("longBylineText", org.json.JSONObject().put("runs", org.json.JSONArray().put(org.json.JSONObject().put("text", "Radio Artist"))))
                .put("lengthText", org.json.JSONObject().put("runs", org.json.JSONArray().put(org.json.JSONObject().put("text", "3:00"))))
                .put("navigationEndpoint", org.json.JSONObject().put("watchEndpoint", org.json.JSONObject()
                    .put("watchEndpointMusicSupportedConfigs", org.json.JSONObject().put("watchEndpointMusicConfig", org.json.JSONObject().put("musicVideoType", "MUSIC_VIDEO_TYPE_ATV"))))))
        val list = org.json.JSONArray().put(row(seed, "Seed"))
        rows.forEach { list.put(row(it.videoId, it.title)) }
        return org.json.JSONObject().put("contents", list).toString()
    }

    private val radio = (1..6).map { JamTrackInput("radio%06d".format(it), "Radio $it", "Radio Artist") }

    @Test
    fun whenOneSongIsLeftThreeSuggestionsGoIn() = runTest {
        val s = setup(tracks = 1, radio = radio)
        assertTrue(s.b.jamCurrent()!!.playing)
        assertTrue(s.asked.isEmpty())
        s.m.setKeepGoing(true)
        advanceTimeBy(1_000)
        val q = s.b.jamCurrent()!!.queue
        assertEquals(listOf("video000001", "radio000001", "radio000002", "radio000003"), q.map { it.videoId })
        assertTrue(q.drop(1).all(JamKeepGoing::isSuggested))
        assertEquals("Radio Artist", JamKeepGoing.clean(q[1].artist))
        // Asked once, for the last song.
        assertEquals(listOf("video000001"), s.asked)
        // The switch is the room's and stays on; its line is said for 0.9.1 phones, not shown here.
        assertTrue(s.b.jamCurrent()!!.keepGoing)
        assertTrue(s.b.jamChatLog().any { it.text == JamKeepGoing.line(true) })
        assertTrue(s.m.lines.value.none { JamKeepGoing.switchOf(it.text) != null })
        s.job.cancel()
    }

    @Test
    fun aJamStartedWithAPlaylistQueuesAllOfItInOrder() = runTest {
        val d = StandardTestDispatcher(testScheduler)
        val b = FakeBackend({ 1_000_000L }, dispatcher = d, startOnboarded = true, activityDispatcher = d)
        val job = Job()
        val m = JamManager(b, CoroutineScope(d + job), clock = { 1_000_000L })
        m.start()
        val songs = (1..3).map { JamTrackInput("video%06d".format(it), "Song $it", "Artist", 200_000) }
        m.startPersonal("Road trip", friendsCanJoin = true, tracks = songs)
        advanceTimeBy(2_000)
        val j = b.jamCurrent()!!
        assertEquals(songs.map { it.videoId }, j.queue.map { it.videoId })
        assertEquals("video000001", j.currentTrack!!.videoId)
        job.cancel()
    }

    @Test
    fun nothingIsAddedWhilePaused() = runTest {
        val s = setup(tracks = 1, radio = radio)
        s.b.jamCommand(JamCommand.Pause)
        advanceTimeBy(500)
        s.m.setKeepGoing(true)
        advanceTimeBy(1_000)
        assertEquals(1, s.b.jamCurrent()!!.queue.size)
        assertTrue(s.asked.isEmpty())
        // Playing again: now it does.
        s.b.jamCommand(JamCommand.Play)
        advanceTimeBy(1_000)
        assertEquals(4, s.b.jamCurrent()!!.queue.size)
        s.job.cancel()
    }

    @Test
    fun withSongsLeftOrSwitchedOffNothingHappens() = runTest {
        val s = setup(tracks = 3, radio = radio)
        s.m.setKeepGoing(true)
        advanceTimeBy(1_000)
        assertEquals(3, s.b.jamCurrent()!!.queue.size)
        assertTrue(s.asked.isEmpty())
        s.m.setKeepGoing(false)
        advanceTimeBy(500)
        s.b.jamCommand(JamCommand.Next)
        s.b.jamCommand(JamCommand.Next)
        advanceTimeBy(1_000)
        assertEquals(3, s.b.jamCurrent()!!.queue.size)
        assertTrue(s.asked.isEmpty())
        assertFalse(s.b.jamCurrent()!!.keepGoing)
        s.job.cancel()
    }

    @Test
    fun aJamThatPlayedToItsEndStartsAgainWhenKeepItGoingIsOn() = runTest {
        // The phone that would have added suggestions was gone while the last song played.
        val s = setup(tracks = 1, radio = radio)
        s.b.jamCommand(JamCommand.Ended(s.b.jamCurrent()!!.current!!))
        advanceTimeBy(500)
        assertTrue(s.b.jamCurrent()!!.finished)
        s.m.setKeepGoing(true)
        advanceTimeBy(1_000)
        val j = s.b.jamCurrent()!!
        assertEquals(listOf("video000001", "radio000001", "radio000002", "radio000003"), j.queue.map { it.videoId })
        assertTrue(j.playing)
        assertEquals("radio000001", j.currentTrack!!.videoId)
        s.job.cancel()
    }

    @Test
    fun aFailedLookupIsNotRetriedInALoop() = runTest {
        val s = setup(tracks = 1, radio = null)
        s.m.setKeepGoing(true)
        advanceTimeBy(60_000)
        assertEquals(1, s.b.jamCurrent()!!.queue.size)
        // One for YouTube Music, one for youtube.com; then it waits for the queue to change.
        assertEquals(2, s.asked.size)
        s.job.cancel()
    }

    @Test
    fun suggestionsSkipWhatWasAlreadyQueued() = runTest {
        val s = setup(tracks = 1, radio = listOf(JamTrackInput("video000001", "Seed again", "")) + radio)
        s.m.setKeepGoing(true)
        advanceTimeBy(1_000)
        assertEquals(listOf("video000001", "radio000001", "radio000002", "radio000003"), s.b.jamCurrent()!!.queue.map { it.videoId })
        s.job.cancel()
    }

    @Test
    fun aListenerWithoutControlCantSwitchIt() = runTest {
        val s = setup(tracks = 1, radio = radio)
        s.m.preview(s.m.jam.value!!.copy(canControl = false, amHost = false, control = JamControlMode.HostOnly))
        val said = ArrayList<String>()
        backgroundScope.launch(StandardTestDispatcher(testScheduler)) { s.m.messages.collect { said += it } }
        advanceTimeBy(10)
        s.m.setKeepGoing(true)
        advanceTimeBy(1_000)
        assertFalse(s.b.jamCurrent()!!.keepGoing)
        assertTrue(said.toString(), said.any { it.startsWith("Only ") })
        s.job.cancel()
    }
}
