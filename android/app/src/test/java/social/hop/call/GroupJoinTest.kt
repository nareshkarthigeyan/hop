package social.hop.call

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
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
import social.hop.data.model.CallStats
import social.hop.data.model.CallUpdate
import social.hop.data.model.Group
import social.hop.data.model.HopEvent
import social.hop.data.model.LiveGroupCall

/** Legs and presence scripted by the test; everything else is the demo backend. */
private class Scripted(private val inner: FakeBackend, val group: Group) : HopBackend by inner {
    private val mine = MutableSharedFlow<HopEvent>(extraBufferCapacity = 64)
    override val events: Flow<HopEvent> = merge(inner.events, mine)
    val started = mutableListOf<Triple<String, Boolean, String?>>()
    val accepted = mutableListOf<String>()
    val declined = mutableListOf<String>()
    var live: LiveGroupCall? = null
    var probes = 0
    private var n = 0

    override suspend fun groups(): List<Group> = listOf(group)
    override suspend fun callStart(feed: String, video: Boolean, session: String?): String {
        started += Triple(feed, video, session)
        return "out${n++}"
    }
    override suspend fun callAccept(callId: String, video: Boolean) { accepted += callId }
    override suspend fun callDecline(callId: String) { declined += callId }
    override suspend fun callEnd(callId: String) {}
    override suspend fun callSetMuted(callId: String, muted: Boolean) {}
    override suspend fun callSetCamera(callId: String, on: Boolean) {}
    override fun callRequestKeyframe(callId: String) {}
    override suspend fun callStats(callId: String): CallStats = CallStats(20, 0f, 5, 12, 0, true)
    override suspend fun callProbeGroup(groupId: String): LiveGroupCall? {
        probes++
        return live?.takeIf { groupId == group.id }
    }

    fun update(callId: String, peer: String, state: CallState, session: String?, video: Boolean = false) {
        mine.tryEmit(HopEvent.CallChanged(CallUpdate(callId, peer, state, video, remoteMuted = false, remoteCameraOn = false, session = session)))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class GroupJoinTest {
    private val dispatcher = StandardTestDispatcher()
    private var now = 1_765_190_000_000L
    private val clock = { now }

    private class Rig(val b: Scripted, val m: CallManager, val group: Group, val session: String, val others: List<String>)

    private suspend fun TestScope.rig(): Rig {
        val fake = FakeBackend(clock, dispatcher = dispatcher, startOnboarded = true, activityDispatcher = dispatcher)
        val maya = fake.feedOf("maya")
        val theo = fake.feedOf("theo")
        val group = fake.createGroup("Trio", listOf(maya, theo))
        val b = Scripted(fake, group)
        val m = CallManager(null, b, backgroundScope, clock)
        m.start()
        runCurrent()
        return Rig(b, m, group, CallManager.newSession(group.id), listOf(maya, theo))
    }

    @Test
    fun aDeclinedGroupCallIsOfferedForJoiningAndJoiningDialsEveryoneInIt() = runTest(dispatcher) {
        val r = rig()
        val (maya, theo) = r.others
        r.b.update("in1", maya, CallState.Incoming, r.session, video = true)
        runCurrent()
        r.m.decline()
        runCurrent()
        val offered = r.m.ongoingGroupCall(r.group.id).first()
        assertNotNull("the call I turned down is still on", offered)
        assertEquals(r.session, offered!!.session)
        assertEquals(listOf(maya), offered.participants.map { it.feed })
        assertFalse(offered.confirmed)

        // A member's phone confirms it, with everyone in it.
        r.b.live = LiveGroupCall(r.session, video = true, participants = listOf(maya, theo))
        r.m.refreshOngoing(r.group.id)
        val confirmed = r.m.ongoingGroupCall(r.group.id).first()!!
        assertTrue(confirmed.confirmed)
        assertEquals(setOf(maya, theo), confirmed.participants.map { it.feed }.toSet())

        advanceTimeBy(CallManager.ENDED_LINGER_MS + 1)
        runCurrent()
        assertTrue(r.m.joinGroup(r.group.id, video = false).isSuccess)
        runCurrent()
        assertEquals(setOf(maya, theo), r.b.started.map { it.first }.toSet())
        assertTrue("every leg carries the running call's session", r.b.started.all { it.third == r.session })
        val s = r.m.state.value!!
        assertTrue(s.joined && s.isGroup && s.outgoing)
        assertEquals(r.group.id, s.groupId)
        assertNull("no banner while I'm in it", r.m.ongoingGroupCall(r.group.id).first())

        // Members pick up; the call is on, and later offers of it are no longer turned away.
        r.b.update("out0", maya, CallState.Active, r.session)
        runCurrent()
        assertEquals(CallState.Active, r.m.state.value!!.state)
        r.b.update("late", theo, CallState.Incoming, r.session)
        runCurrent()
        assertTrue("late" in r.b.accepted)
        assertFalse("late" in r.b.declined)
    }

    @Test
    fun aCallNobodyReportsAnyMoreIsForgotten() = runTest(dispatcher) {
        val r = rig()
        r.b.update("in1", r.others[0], CallState.Incoming, r.session)
        runCurrent()
        // Rings out.
        r.b.update("in1", r.others[0], CallState.Ended("missed"), r.session)
        runCurrent()
        assertNotNull(r.m.ongoingGroupCall(r.group.id).first())
        // Members on 0.3 can't answer: what this phone saw is kept for a while...
        r.m.refreshOngoing(r.group.id)
        assertNotNull(r.m.ongoingGroupCall(r.group.id).first())
        // ...then dropped.
        now += CallManager.HINT_TTL_MS + 1
        r.m.refreshOngoing(r.group.id)
        assertNull(r.m.ongoingGroupCall(r.group.id).first())
        assertTrue(r.m.joinGroup(r.group.id, false).isFailure)
        assertTrue(r.b.started.isEmpty())
    }

    @Test
    fun aConfirmedCallDisappearsAsSoonAsMembersSayItIsOver() = runTest(dispatcher) {
        val r = rig()
        r.b.live = LiveGroupCall(r.session, video = false, participants = listOf(r.others[0], r.others[1]))
        r.m.refreshOngoing(r.group.id)
        assertNotNull(r.m.ongoingGroupCall(r.group.id).first())
        r.b.live = null
        r.m.refreshOngoing(r.group.id)
        assertNull(r.m.ongoingGroupCall(r.group.id).first())
    }

    @Test
    fun leavingACallThatGoesOnWithoutMeOffersARejoin() = runTest(dispatcher) {
        val r = rig()
        r.m.placeGroup(r.group, false)
        runCurrent()
        val legs = r.m.state.value!!.legs
        val session = r.b.started.first().third!!
        legs.forEach { r.b.update(it.callId, it.peer.feed, CallState.Active, session) }
        runCurrent()
        r.m.end()
        runCurrent()
        val rejoin = r.m.ongoingGroupCall(r.group.id).first()
        assertNotNull(rejoin)
        assertEquals(session, rejoin!!.session)
        assertEquals(2, rejoin.participants.size)
    }

    @Test
    fun aCallIPlacedThatNobodyAnsweredIsNotOffered() = runTest(dispatcher) {
        val r = rig()
        r.m.placeGroup(r.group, false)
        runCurrent()
        val legs = r.m.state.value!!.legs
        val session = r.b.started.first().third!!
        legs.forEach { r.b.update(it.callId, it.peer.feed, CallState.Ended("no answer"), session) }
        runCurrent()
        advanceTimeBy(CallManager.ENDED_LINGER_MS + 1)
        runCurrent()
        assertNull(r.m.ongoingGroupCall(r.group.id).first())
        val entry = r.m.history.forGroup(r.group.id).first().single()
        assertEquals(CallOutcome.NoAnswer, entry.outcome)
        assertEquals(CallDirection.Outgoing, entry.direction)
    }
}
