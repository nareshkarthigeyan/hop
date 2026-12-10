package social.hop.jam

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.model.HopException
import social.hop.data.model.JamCommand
import social.hop.data.model.JamControl
import social.hop.data.model.JamControlMode
import social.hop.data.model.JamTrackInput

/** Who may control a Jam: the rules (the same as hop-proto's `Control`), demo mode, and the manager. */
class JamControlTest {
    private val host = "@host"
    private val a = "@a"
    private val b = "@b"

    @Test
    fun theHostAlwaysControls() {
        for (mode in JamControlMode.entries) {
            assertTrue(mode.name, JamControl.canControl(mode, emptyList(), host, host))
        }
    }

    @Test
    fun everyoneIsTheDefaultAndLetsAnyoneControl() {
        assertTrue(JamControl.canControl(JamControlMode.Everyone, emptyList(), a, host))
    }

    @Test
    fun onlyTheHost() {
        assertFalse(JamControl.canControl(JamControlMode.HostOnly, listOf(a), a, host))
    }

    @Test
    fun chosenPeople() {
        assertTrue(JamControl.canControl(JamControlMode.Chosen, listOf(a), a, host))
        assertFalse(JamControl.canControl(JamControlMode.Chosen, listOf(a), b, host))
    }

    @Test
    fun withoutControlYouMayAppendRemoveYourOwnAndReportEnds() {
        val mine = setOf(1, 2)
        fun ok(c: JamCommand) = JamControl.allowedWithoutControl(c, current = 1) { it in mine }
        assertTrue(ok(JamCommand.Add(listOf(JamTrackInput("dQw4w9WgXcQ", "x", "y")))))
        assertFalse("play next jumps the queue", ok(JamCommand.Add(listOf(JamTrackInput("dQw4w9WgXcQ", "x", "y")), playNext = true)))
        assertTrue(ok(JamCommand.Ended(1)))
        assertTrue("mine, not playing", ok(JamCommand.Remove(2)))
        assertFalse("mine, but playing", ok(JamCommand.Remove(1)))
        assertFalse("someone else's", ok(JamCommand.Remove(3)))
        for (c in listOf(JamCommand.Play, JamCommand.Pause, JamCommand.Next, JamCommand.Prev, JamCommand.Seek(5), JamCommand.Select(2), JamCommand.Move(2, 0))) {
            assertFalse(c.toString(), ok(c))
        }
    }

    @Test
    fun grantingKeepsOnlyPeopleInTheRoom() {
        val members = listOf(host, a, b)
        var list = JamControl.grant(emptyList(), a, true, members)
        list = JamControl.grant(list, a, true, members)
        assertEquals(listOf(a), list)
        assertEquals(listOf(a), JamControl.grant(list, "@stranger", true, members))
        list = JamControl.grant(list, b, true, members)
        assertEquals(listOf(b), JamControl.grant(list, a, false, members))
        assertEquals(listOf(a), JamControl.grant(listOf(a, b), host, false, listOf(host, a)))
    }

    private fun TestScope.backend(): FakeBackend {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return FakeBackend({ 1_000_000L }, simulateActivity = true, dispatcher = dispatcher, startOnboarded = true, activityDispatcher = dispatcher)
    }

    /** I host a Jam with maya in it, something playing. */
    private suspend fun TestScope.hosting(b: FakeBackend): String {
        val maya = b.feedOf("maya")
        b.jamStart(maya, "Friday")
        advanceTimeBy(3_000) // the demo friend joins
        b.jamCommand(JamCommand.Add(listOf(JamTrackInput("dQw4w9WgXcQ", "Never", "Rick", 213_000), JamTrackInput("CCHdMIEGaaM", "Get Lucky", "Daft Punk"))))
        assertEquals(2, b.jamCurrent()!!.members.size)
        return maya
    }

    @Test
    fun theHostSetsControlAndHandsOver() = runTest {
        val b = backend()
        val maya = hosting(b)
        assertEquals(JamControlMode.Everyone, b.jamCurrent()!!.control)
        b.jamSetControl(JamControlMode.Chosen)
        b.jamGrantControl(maya, true)
        var j = b.jamCurrent()!!
        assertEquals(listOf(maya), j.controllers)
        assertTrue(j.canControl(maya))
        b.jamGrantControl(maya, false)
        b.jamSetControl(JamControlMode.HostOnly)
        j = b.jamCurrent()!!
        assertFalse(j.canControl(maya))
        assertTrue(j.canControl)

        // Make maya host: I stay, last in the list, and her rule (only the host) now binds me.
        b.jamMakeHost(maya)
        j = b.jamCurrent()!!
        assertFalse(j.amHost)
        assertEquals(maya, j.host.feed)
        assertEquals(maya, j.members.first().feed)
        assertTrue(j.members.last().isMe)
        assertFalse(j.canControl)
        try {
            b.jamCommand(JamCommand.Pause)
            fail("a member without control can't pause")
        } catch (_: HopException) {
        }
        assertTrue(b.jamCurrent()!!.playing)
        // Appending still works for everyone.
        b.jamCommand(JamCommand.Add(listOf(JamTrackInput("jfKfPfyJRdk", "lofi", "Lofi Girl"))))
        assertEquals(3, b.jamCurrent()!!.queue.size)
        // Only the host changes the rules.
        try {
            b.jamSetControl(JamControlMode.Everyone)
            fail("only the host")
        } catch (_: HopException) {
        }
    }

    @Test
    fun theManagerDoesNotSendWhatTheHostWouldIgnore() = runTest {
        val b = backend()
        val maya = hosting(b)
        b.jamSetControl(JamControlMode.HostOnly)
        b.jamMakeHost(maya)
        val job = kotlinx.coroutines.Job()
        val scope = kotlinx.coroutines.CoroutineScope(StandardTestDispatcher(testScheduler) + job)
        val m = JamManager(b, scope, clock = { 1_000_000L })
        m.start()
        advanceTimeBy(200)
        val j = m.jam.value
        assertNotNull(j)
        assertFalse(j!!.canControl)
        val said = scope.async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { m.messages.first() }
        m.command(JamCommand.Pause)
        advanceTimeBy(200)
        assertTrue(m.jam.value!!.playing)
        assertTrue(b.jamCurrent()!!.playing)
        assertEquals(JamControl.hint(j), said.await())
        assertTrue(j.allows(JamCommand.Add(listOf(JamTrackInput("jfKfPfyJRdk", "lofi", "")))))
        job.cancel()
    }

    @Test
    fun pictureInPictureOnlyForAPlayingJam() = runTest {
        val b = backend()
        hosting(b)
        val j = b.jamCurrent()!!
        assertTrue(JamPip.wanted(j, JamMode.Video))
        assertFalse(JamPip.wanted(j.copy(playing = false), JamMode.Video))
        assertFalse(JamPip.wanted(j.copy(current = null), JamMode.Video))
        assertFalse(JamPip.wanted(null, JamMode.Video))
        // Audio mode has nothing to watch: no window (background play, or a pause in the Play build).
        assertFalse(JamPip.wanted(j, JamMode.Music))
    }
}
