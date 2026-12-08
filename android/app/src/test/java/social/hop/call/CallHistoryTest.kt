package social.hop.call

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.model.CallState
import social.hop.ui.TestData
import social.hop.ui.call.callLogDuration
import social.hop.ui.call.callLogLabel

@OptIn(ExperimentalCoroutinesApi::class)
class CallHistoryTest {
    private val dispatcher = StandardTestDispatcher()
    private var now = 1_765_190_000_000L
    private val clock = { now }

    private val maya = TestData.person("maya", "Maya Lind")
    private val theo = TestData.person("theo", "Theo Ruiz")

    private fun call(outgoing: Boolean, state: CallState, activeSince: Long? = null, video: Boolean = false) =
        CallUi("c1", maya, outgoing = outgoing, state = state, video = video, cameraOn = video, activeSince = activeSince, startedAt = 1_000)

    // ---- Outcome mapping ------------------------------------------------------------------

    @Test
    fun unansweredCallsMapToTheRightOutcome() {
        val cases = listOf(
            Triple(true, "declined", CallOutcome.Declined),
            Triple(true, "no answer", CallOutcome.NoAnswer),
            Triple(true, "busy", CallOutcome.NoAnswer),
            Triple(true, "hangup", CallOutcome.NoAnswer),
            Triple(true, "unreachable", CallOutcome.Failed),
            Triple(true, "refused", CallOutcome.Failed),
            Triple(true, "connection lost", CallOutcome.Failed),
            Triple(false, "declined", CallOutcome.Declined),
            Triple(false, "hangup", CallOutcome.Declined),
            Triple(false, "missed", CallOutcome.Missed),
            Triple(false, "ended", CallOutcome.Missed),
            Triple(false, "connection lost", CallOutcome.Failed),
        )
        for ((outgoing, reason, want) in cases) assertEquals("$outgoing/$reason", want, CallLog.unansweredOutcome(outgoing, reason))
    }

    @Test
    fun anAnsweredCallRecordsHowLongItWasConnected() {
        val e = CallLog.entryFor(call(true, CallState.Ended("hangup"), activeSince = 5_000, video = true), endedAt = 257_000)!!
        assertEquals(CallOutcome.Answered, e.outcome)
        assertEquals(252_000, e.durationMs)
        assertEquals(1_000, e.startedAt)
        assertEquals(CallDirection.Outgoing, e.direction)
        assertTrue(e.video)
        assertEquals(maya.feed, e.peer)
        assertNull(e.groupId)
        // Any end reason counts once it had connected, even a lost connection.
        assertEquals(CallOutcome.Answered, CallLog.entryFor(call(false, CallState.Ended("connection lost"), activeSince = 5_000), 6_000)!!.outcome)
    }

    @Test
    fun aCallStillGoingHasNoEntry() {
        assertNull(CallLog.entryFor(call(true, CallState.Active, activeSince = 5_000), 6_000))
        assertNull(CallLog.entryFor(call(false, CallState.Incoming), 6_000))
    }

    @Test
    fun aGroupCallIPlacedIsJudgedByHowItsLegsEnded() {
        fun group(vararg reasons: String) = CallUi(
            "s".repeat(24), maya, outgoing = true, state = CallState.Ended(reasons.last()), video = false, cameraOn = false,
            session = "s".repeat(24), groupId = "g1", startedAt = 1_000,
            legs = reasons.mapIndexed { i, r -> Leg("l$i", if (i == 0) maya else theo, CallState.Ended(r)) },
        )
        assertEquals(CallOutcome.Declined, CallLog.entryFor(group("declined", "declined"), 2_000)!!.outcome)
        assertEquals(CallOutcome.NoAnswer, CallLog.entryFor(group("declined", "no answer"), 2_000)!!.outcome)
        assertEquals(CallOutcome.Failed, CallLog.entryFor(group("unreachable", "refused"), 2_000)!!.outcome)
        val e = CallLog.entryFor(group("declined", "declined"), 2_000)!!
        assertEquals("g1", e.groupId)
        assertTrue(e.isGroup)
    }

    // ---- Storage ----------------------------------------------------------------------------

    @Test
    fun entriesRoundTripThroughTheFileFormatAndJunkIsSkipped() {
        val a = CallLogEntry("c1", maya.feed, null, CallDirection.Incoming, true, 1_000, 61_000, CallOutcome.Answered)
        val b = CallLogEntry("s1", theo.feed, "g1", CallDirection.Outgoing, false, 2_000, 0, CallOutcome.NoAnswer)
        for (e in listOf(a, b)) assertEquals(e, CallLog.decode(CallLog.encode(e)))
        for (junk in listOf("", "c1\tx", "c2\t" + CallLog.encode(a).substringAfter('\t'), CallLog.encode(a).replace("Answered", "Exploded"))) {
            assertNull(junk, CallLog.decode(junk))
        }
    }

    @Test
    fun mergingKeepsTheNewestCopyOfEachCallOldestFirstAndCapped() {
        fun e(id: String, at: Long, o: CallOutcome = CallOutcome.Missed) = CallLogEntry(id, maya.feed, null, CallDirection.Incoming, false, at, 0, o)
        val merged = CallHistory.merge(listOf(e("b", 20), e("a", 10)), listOf(e("b", 20, CallOutcome.Declined), e("c", 5)))
        assertEquals(listOf("c", "a", "b"), merged.map { it.id })
        assertEquals(CallOutcome.Declined, merged.last().outcome)
        val many = (0 until CallHistory.CAP + 7).map { e("x$it", it.toLong()) }
        val capped = CallHistory.merge(many, emptyList())
        assertEquals(CallHistory.CAP, capped.size)
        assertEquals("x7", capped.first().id)
    }

    @Test
    fun historyFiltersByPersonAndGroupAndPersists() = runTest(dispatcher) {
        val stored = CallLogEntry("old", maya.feed, null, CallDirection.Outgoing, false, 1, 0, CallOutcome.NoAnswer)
        val store = MemoryCallLogStore(listOf(stored))
        val h = CallHistory(store, backgroundScope)
        runCurrent()
        h.record(CallLogEntry("g", maya.feed, "g1", CallDirection.Incoming, false, 3, 0, CallOutcome.Missed))
        h.record(CallLogEntry("t", theo.feed, null, CallDirection.Incoming, true, 2, 9_000, CallOutcome.Answered))
        runCurrent()
        assertEquals(listOf("old"), h.forPeer(maya.feed).first().map { it.id })
        assertEquals(listOf("t"), h.forPeer(theo.feed).first().map { it.id })
        assertEquals(listOf("g"), h.forGroup("g1").first().map { it.id })
        assertEquals(listOf("old", "t", "g"), store.saved.map { it.id })
    }

    // ---- Recording from the call manager ------------------------------------------------------

    @Test
    fun theCallManagerRecordsEveryCallAsItEnds() = runTest(dispatcher) {
        val b = FakeBackend(clock, dispatcher = dispatcher, startOnboarded = true, activityDispatcher = dispatcher)
        val store = MemoryCallLogStore()
        val m = CallManager(null, b, backgroundScope, clock, store)
        m.start()
        runCurrent()
        val mayaP = b.profile(b.feedOf("maya"))

        // Answered, 3 minutes.
        m.place(mayaP, video = false)
        advanceTimeBy(FakeBackend.CALL_RING_MS + FakeBackend.CALL_ANSWER_MS + FakeBackend.CALL_CONNECT_MS + 1)
        runCurrent()
        now += 180_000
        m.end()
        runCurrent()
        advanceTimeBy(CallManager.ENDED_LINGER_MS + 1)
        runCurrent()

        // Missed: rings out.
        b.simulateIncomingCall("maya", video = true)
        runCurrent()
        advanceTimeBy(FakeBackend.CALL_RING_TIMEOUT_MS + 1)
        runCurrent()
        advanceTimeBy(CallManager.ENDED_LINGER_MS + 1)
        runCurrent()

        // Declined by me.
        b.simulateIncomingCall("maya")
        runCurrent()
        m.decline()
        runCurrent()

        val log = m.history.forPeer(mayaP.feed).first()
        assertEquals(listOf(CallOutcome.Answered, CallOutcome.Missed, CallOutcome.Declined), log.map { it.outcome })
        assertEquals(180_000L, log[0].durationMs)
        assertEquals(listOf(CallDirection.Outgoing, CallDirection.Incoming, CallDirection.Incoming), log.map { it.direction })
        assertEquals(listOf(false, true, false), log.map { it.video })
        assertEquals("Voice call · 3:00", callLogLabel(log[0]))
        assertEquals("Missed video call", callLogLabel(log[1]))
        assertEquals("Voice call · Declined", callLogLabel(log[2]))
        assertEquals(3, store.saved.size)
    }

    @Test
    fun labelsReadNaturally() {
        fun e(o: CallOutcome, video: Boolean = false, group: Boolean = false, ms: Long = 0) =
            CallLogEntry("x", maya.feed, if (group) "g" else null, CallDirection.Outgoing, video, 0, ms, o)
        assertEquals("Voice call · 4:12", callLogLabel(e(CallOutcome.Answered, ms = 252_000)))
        assertEquals("Video call · Declined", callLogLabel(e(CallOutcome.Declined, video = true)))
        assertEquals("Missed call", callLogLabel(e(CallOutcome.Missed)))
        assertEquals("Missed group call", callLogLabel(e(CallOutcome.Missed, group = true)))
        assertEquals("Group video call · No answer", callLogLabel(e(CallOutcome.NoAnswer, video = true, group = true)))
        assertEquals("Voice call · Couldn't connect", callLogLabel(e(CallOutcome.Failed)))
        assertEquals("1:02:09", callLogDuration(3_729_000))
        assertEquals("0:42", callLogDuration(42_400))
    }
}
