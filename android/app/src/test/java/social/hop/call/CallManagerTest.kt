package social.hop.call

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.model.CallState
import social.hop.data.model.CallStats
import social.hop.ui.call.callStatus
import social.hop.ui.call.duration

@OptIn(ExperimentalCoroutinesApi::class)
class CallManagerTest {
    private val dispatcher = StandardTestDispatcher()
    private var now = 1_765_190_000_000L
    private val clock = { now }

    private fun TestScope.setup(): Pair<FakeBackend, CallManager> {
        val b = FakeBackend(clock, dispatcher = dispatcher, startOnboarded = true, activityDispatcher = dispatcher)
        val m = CallManager(null, b, backgroundScope, clock)
        m.start()
        runCurrent()
        return b to m
    }

    @Test
    fun placeRingAnswerMuteEnd() = runTest(dispatcher) {
        val (b, m) = setup()
        val maya = b.profile(b.feedOf("maya"))
        assertTrue(m.place(maya, video = false).isSuccess)
        runCurrent()
        assertEquals(CallState.Outgoing, m.state.value?.state)
        advanceTimeBy(FakeBackend.CALL_RING_MS + 1)
        runCurrent()
        assertEquals(CallState.Ringing, m.state.value?.state)
        advanceTimeBy(FakeBackend.CALL_ANSWER_MS + FakeBackend.CALL_CONNECT_MS + 1)
        runCurrent()
        val active = m.state.value!!
        assertEquals(CallState.Active, active.state)
        assertNotNull(active.activeSince)
        m.toggleMute()
        runCurrent()
        assertTrue(m.state.value!!.muted)
        assertTrue(b.currentCallMuted())
        m.end()
        runCurrent()
        assertTrue(m.state.value!!.ended)
        assertNull(b.currentCallId())
        advanceTimeBy(CallManager.ENDED_LINGER_MS + 1)
        runCurrent()
        assertNull("the ended screen clears itself", m.state.value)
    }

    @Test
    fun onlyOneCallAtATime() = runTest(dispatcher) {
        val (b, m) = setup()
        m.place(b.profile(b.feedOf("maya")), false)
        runCurrent()
        assertTrue(m.place(b.profile(b.feedOf("theo")), false).isFailure)
    }

    @Test
    fun receiveAndAcceptWithVideo() = runTest(dispatcher) {
        val (b, m) = setup()
        b.simulateIncomingCall("theo", video = true)
        runCurrent()
        val incoming = m.state.value!!
        assertTrue(incoming.ringing)
        assertTrue(incoming.video)
        assertFalse("camera stays off until you answer", incoming.cameraOn)
        m.accept(video = true)
        advanceTimeBy(FakeBackend.CALL_CONNECT_MS + 1)
        runCurrent()
        assertEquals(CallState.Active, m.state.value?.state)
        assertTrue(m.state.value!!.cameraOn)
        b.simulateRemoteHangup()
        runCurrent()
        assertTrue(m.state.value!!.ended)
    }

    @Test
    fun answeringWithoutCameraIsAudioOnlyWithANote() = runTest(dispatcher) {
        val (b, m) = setup()
        b.simulateIncomingCall("theo", video = true)
        runCurrent()
        val media = decideCallMedia(wantVideo = true, mic = Access.Granted, camera = Access.Blocked)
        m.accept(media.video, media.note)
        advanceTimeBy(FakeBackend.CALL_CONNECT_MS + 1)
        runCurrent()
        assertEquals(CallState.Active, m.state.value?.state)
        assertFalse("the camera stays off", m.state.value!!.cameraOn)
        assertEquals(CallNote(CallNote.Device.Camera, blocked = true), m.note.value)
        // Turning the camera on later (permission granted) clears the note.
        m.toggleCamera()
        runCurrent()
        assertTrue(m.state.value!!.cameraOn)
        assertNull(m.note.value)
        m.end()
        runCurrent()
    }

    @Test
    fun aNewCallStartsWithoutAnOldNote() = runTest(dispatcher) {
        val (b, m) = setup()
        m.place(b.profile(b.feedOf("maya")), video = false, note = CallNote(CallNote.Device.Camera, blocked = false))
        runCurrent()
        assertNotNull(m.note.value)
        m.end()
        advanceTimeBy(CallManager.ENDED_LINGER_MS + 1)
        runCurrent()
        b.simulateIncomingCall("theo")
        runCurrent()
        assertNull(m.note.value)
    }

    @Test
    fun declineEndsTheCall() = runTest(dispatcher) {
        val (b, m) = setup()
        b.simulateIncomingCall("maya")
        runCurrent()
        m.decline()
        runCurrent()
        assertTrue(m.state.value!!.ended)
        assertNull(b.currentCallId())
        advanceUntilIdle()
    }

    @Test
    fun statusLines() = runTest(dispatcher) {
        val (b, m) = setup()
        b.simulateIncomingCall("maya")
        runCurrent()
        val s = m.state.value!!
        assertEquals("Incoming call", callStatus(s, now))
        assertEquals("02:05", callStatus(s.copy(state = CallState.Active, activeSince = now - 125_000), now))
        assertEquals("1:00:01", duration(3_601_000))
        assertEquals("Missed call", callStatus(s.copy(state = CallState.Ended("missed")), now))
        assertEquals("No answer", callStatus(s.copy(outgoing = true, state = CallState.Ended("missed")), now))
        m.decline()
        advanceUntilIdle()
    }

    @Test
    fun qualityFromStats() {
        assertEquals(CallQuality.Good, CallStats(40, 0.5f, 5, 32, 600, true).quality())
        assertEquals(CallQuality.Fair, CallStats(350, 0.5f, 5, 32, 600, true).quality())
        assertEquals(CallQuality.Poor, CallStats(80, 12f, 5, 32, 600, false).quality())
    }
}
