package social.hop.call

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.merge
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
import social.hop.data.HopBackend
import social.hop.data.fake.FakeBackend
import social.hop.data.model.CallState
import social.hop.data.model.CallUpdate
import social.hop.data.model.HopEvent

/** A call I placed that nobody answered waits for my choice; every other end clears quickly. */
@OptIn(ExperimentalCoroutinesApi::class)
class NoAnswerTest {
    private val dispatcher = StandardTestDispatcher()
    private val now = 1_765_190_000_000L

    private class Scripted(inner: FakeBackend) : HopBackend by inner {
        private val mine = MutableSharedFlow<HopEvent>(extraBufferCapacity = 16)
        override val events: Flow<HopEvent> = merge(inner.events, mine)
        override suspend fun callStart(feed: String, video: Boolean, session: String?): String = "c1"
        override suspend fun callEnd(callId: String) {}
        fun ended(peer: String, reason: String) =
            mine.tryEmit(HopEvent.CallChanged(CallUpdate("c1", peer, CallState.Ended(reason), false, remoteMuted = false, remoteCameraOn = false, session = null)))
    }

    private suspend fun TestScope.placed(): Triple<Scripted, CallManager, String> {
        val fake = FakeBackend({ now }, dispatcher = dispatcher, startOnboarded = true, activityDispatcher = dispatcher)
        val b = Scripted(fake)
        val m = CallManager(null, b, backgroundScope, { now })
        m.start()
        runCurrent()
        val maya = fake.profile(fake.feedOf("maya"))
        assertTrue(m.place(maya, video = false).isSuccess)
        runCurrent()
        return Triple(b, m, maya.feed)
    }

    @Test
    fun noAnswerStaysUntilIChooseOrThirtySeconds() = runTest(dispatcher) {
        val (b, m, maya) = placed()
        b.ended(maya, "no answer")
        runCurrent()
        val ended = m.state.value!!
        assertTrue(ended.ended)
        assertTrue(CallManager.waitsForChoice(ended))
        advanceTimeBy(CallManager.ENDED_LINGER_MS + 1)
        runCurrent()
        assertNotNull("still waiting for Try again / Send a message", m.state.value)
        advanceTimeBy(CallManager.NO_ANSWER_LINGER_MS)
        runCurrent()
        assertNull("gives up on its own", m.state.value)
    }

    @Test
    fun closeClearsAtOnce() = runTest(dispatcher) {
        val (b, m, maya) = placed()
        b.ended(maya, "declined")
        runCurrent()
        assertNotNull(m.state.value)
        m.dismissEnded()
        assertNull(m.state.value)
        assertFalse(m.minimized.value)
    }

    @Test
    fun otherEndsKeepTheShortLinger() = runTest(dispatcher) {
        val (b, m, maya) = placed()
        b.ended(maya, "remote")
        runCurrent()
        assertFalse(CallManager.waitsForChoice(m.state.value!!))
        advanceTimeBy(CallManager.ENDED_LINGER_MS + 1)
        runCurrent()
        assertNull(m.state.value)
    }

    @Test
    fun onlyMyUnansweredOneToOneCallsWait() {
        val peer = social.hop.data.model.Profile(
            feed = "@maya", handle = "maya", generatedName = "Maya", displayName = null, bio = null, avatarSeed = ByteArray(0), hop = 1,
            followingCount = 0, followersCount = 0, postsCount = 0, isMe = false, iFollow = true, followsMe = true, blocked = false,
        )
        fun call(reason: String, outgoing: Boolean = true, active: Long? = null) =
            CallUi("c", peer, outgoing, CallState.Ended(reason), video = false, cameraOn = false, activeSince = active)
        for (r in CallManager.NO_ANSWER_REASONS) assertTrue(r, CallManager.waitsForChoice(call(r)))
        assertFalse("incoming", CallManager.waitsForChoice(call("missed", outgoing = false)))
        assertFalse("talked, then ended", CallManager.waitsForChoice(call("remote", active = now)))
        assertFalse("I hung up", CallManager.waitsForChoice(call("hangup")))
        assertFalse("not following", CallManager.waitsForChoice(call(CallGate.NOT_FOLLOWING)))
        assertEquals(30_000L, CallManager.NO_ANSWER_LINGER_MS)
    }
}
