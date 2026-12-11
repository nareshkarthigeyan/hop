package social.hop.service

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.NudgeKind
import social.hop.data.fake.FakeBackend
import social.hop.data.model.ChatAppKind
import social.hop.data.model.HopEvent

/**
 * #124: a Wave popped up as a poke. The core reports the nudge before the kind record that
 * follows it, and the notifier waited for the kind from inside its own (sequential) event loop,
 * so the kind could only arrive after the wait gave up.
 */
class NudgeCenterTest {
    private var now = 1_765_400_000_000L

    private fun container(): Pair<AppContainer, FakeBackend> {
        val b = FakeBackend({ now }, startOnboarded = true)
        return AppContainer(null, b, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now }) to b
    }

    /** Collects like the notifier: one event at a time, waiting for the kind inside the loop. */
    private fun receiveFirst(kind: NudgeKind?): NudgeKind = runBlocking(Dispatchers.Default) {
        val (c, b) = container()
        val maya = b.feedOf("maya")
        val listening = c.nudges.listen(this, b.events)
        val got = CompletableDeferred<NudgeKind>()
        val loop = launch(start = CoroutineStart.UNDISPATCHED) {
            b.events.collect { e -> if (e is HopEvent.Nudged) got.complete(c.nudges.received(e.fromFeed, e.ts, "Maya").kind) }
        }
        if (kind == null) b.simulateNudgeFrom(maya) else b.simulateNudgeFrom(maya, ChatAppKind.NUDGE_KIND, kind.encode())
        val out = withTimeout(5_000) { got.await() }
        loop.cancelAndJoin()
        listening.cancelAndJoin()
        out
    }

    @Test
    fun aWaveIsAWaveEvenWhenItsKindComesAfterTheNudge() {
        assertEquals(NudgeKind.WAVE, receiveFirst(NudgeKind.WAVE))
        assertEquals(NudgeKind.HUG, receiveFirst(NudgeKind.HUG))
    }

    @Test
    fun anOldAppsNudgeIsAPoke() {
        assertEquals(NudgeKind.POKE, receiveFirst(null))
    }
}
