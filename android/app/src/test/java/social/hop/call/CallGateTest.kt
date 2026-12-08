package social.hop.call

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.model.CallState
import social.hop.data.model.Profile
import social.hop.ui.call.callStatus

@OptIn(ExperimentalCoroutinesApi::class)
class CallGateTest {
    private fun person(iFollow: Boolean, followsMe: Boolean, hop: Int? = 1, blocked: Boolean = false, isMe: Boolean = false) = Profile(
        feed = "f", handle = "maya", generatedName = "Maya Reed", displayName = null, bio = null,
        avatarSeed = ByteArray(32), hop = hop, followingCount = 0, followersCount = 0, postsCount = 0,
        isMe = isMe, iFollow = iFollow, followsMe = followsMe, blocked = blocked,
    )

    // ---- Caller side -------------------------------------------------------------------------

    @Test
    fun mutualFollowsMayCall() {
        assertEquals(CallGate.Outgoing.Call, CallGate.outgoing(person(iFollow = true, followsMe = true)))
    }

    @Test
    fun notMutualExplainsWithTheRightActions() {
        assertEquals(CallGate.Outgoing.Explain(follow = false, ask = true), CallGate.outgoing(person(iFollow = true, followsMe = false, hop = 1)))
        assertEquals(CallGate.Outgoing.Explain(follow = true, ask = false), CallGate.outgoing(person(iFollow = false, followsMe = true, hop = 2)))
        assertEquals(CallGate.Outgoing.Explain(follow = true, ask = true), CallGate.outgoing(person(iFollow = false, followsMe = false, hop = 2)))
    }

    @Test
    fun unreachablePeopleAreNotExplained() {
        assertEquals(CallGate.Outgoing.Unreachable, CallGate.outgoing(person(true, true, blocked = true)))
        assertEquals(CallGate.Outgoing.Unreachable, CallGate.outgoing(person(true, true, hop = null)))
        assertEquals(CallGate.Outgoing.Unreachable, CallGate.outgoing(person(false, false, hop = 0, isMe = true)))
    }

    @Test
    fun askTextIsAPlainMessage() {
        assertEquals("📞 Maya Reed would like to call you. Follow them back to take calls.", CallGate.askText(person(true, true)))
    }

    // ---- Callee side -------------------------------------------------------------------------

    @Test
    fun onlyMutualFollowsRing() {
        assertTrue(CallGate.mayRing(person(true, true), null))
        assertFalse(CallGate.mayRing(person(true, false), null))
        assertFalse(CallGate.mayRing(person(false, true), null))
        assertFalse(CallGate.mayRing(person(true, true, blocked = true), null))
        assertFalse("unknown caller", CallGate.mayRing(null, null))
    }

    @Test
    fun groupCallLegsAreNotGated() {
        assertTrue(CallGate.mayRing(person(false, false), "0123456789abcdef01234567"))
    }

    @Test
    fun refusedCallsAreMissedForTheCalleeAndDeclinedForTheCaller() {
        assertEquals(CallOutcome.Missed, CallLog.unansweredOutcome(outgoing = false, reason = CallGate.NOT_FOLLOWING))
        assertEquals(CallOutcome.Declined, CallLog.unansweredOutcome(outgoing = true, reason = CallGate.NOT_FOLLOWING))
    }

    // ---- With CallManager on FakeBackend ------------------------------------------------------

    private val dispatcher = StandardTestDispatcher()
    private val now = 1_765_190_000_000L

    private fun TestScope.setup(): Pair<FakeBackend, CallManager> {
        val b = FakeBackend({ now }, dispatcher = dispatcher, startOnboarded = true, activityDispatcher = dispatcher)
        val m = CallManager(null, b, backgroundScope, { now })
        m.start()
        runCurrent()
        return b to m
    }

    @Test
    fun aCallFromSomeoneIDontFollowBackNeverRingsAndIsMissed() = runTest(dispatcher) {
        val (b, m) = setup()
        // Fern is followed by me but doesn't follow me: the core refuses, the app logs it.
        b.simulateIncomingCall("fern")
        runCurrent()
        assertNull("never rings", m.state.value)
        val log = m.history.forPeer(b.feedOf("fern")).first()
        assertEquals(listOf(CallOutcome.Missed), log.map { it.outcome })
        assertEquals(listOf(CallDirection.Incoming), log.map { it.direction })
    }

    @Test
    fun theAppDeclinesWhenTheCoreLetsOneThrough() = runTest(dispatcher) {
        val (b, m) = setup()
        b.simulateIncomingCall("fern", skipFollowCheck = true)
        runCurrent()
        assertNull("never rings", m.state.value)
        assertNull("declined", b.currentCallId())
        assertEquals(listOf(CallOutcome.Missed), m.history.forPeer(b.feedOf("fern")).first().map { it.outcome })
    }

    @Test
    fun mutualFollowsStillRing() = runTest(dispatcher) {
        val (b, m) = setup()
        b.simulateIncomingCall("maya")
        runCurrent()
        assertTrue(m.state.value!!.ringing)
        m.decline()
        runCurrent()
    }

    @Test
    fun callerSeesWhyTheCallWasTurnedAway() = runTest(dispatcher) {
        val (b, m) = setup()
        val fern = b.profile(b.feedOf("fern"))
        assertTrue(CallGate.outgoing(fern) is CallGate.Outgoing.Explain)
        // Placed anyway (a stale view): the callee turns it away and the screen says why.
        m.place(fern, video = false)
        advanceTimeBy(FakeBackend.CALL_RING_MS + 1)
        runCurrent()
        val s = m.state.value!!
        assertEquals(CallState.Ended(CallGate.NOT_FOLLOWING), s.state)
        assertEquals("${fern.name} takes calls from people they follow", callStatus(s, now))
    }

    @Test
    fun followingBackMakesItMutual() = runTest(dispatcher) {
        val (b, m) = setup()
        val priya = b.profile(b.feedOf("priya"))
        b.unfollow(priya.feed)
        val (fresh, d) = m.outgoingGate(priya)
        assertEquals(CallGate.Outgoing.Explain(follow = true, ask = false), d)
        val after = m.followForCalls(fresh).getOrThrow()
        assertEquals(CallGate.Outgoing.Call, CallGate.outgoing(after))
    }

    @Test
    fun askToCallSendsAPlainDm() = runTest(dispatcher) {
        val (b, m) = setup()
        val fern = b.profile(b.feedOf("fern"))
        assertTrue(m.askToCall(fern).isSuccess)
        val me = b.me()
        assertTrue(b.messages(fern.feed, 50).any { it.text == CallGate.askText(me) })
    }
}
