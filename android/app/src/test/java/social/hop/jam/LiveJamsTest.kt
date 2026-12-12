package social.hop.jam

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.model.LiveJam

/** Discover's Jams, kept fresh by what the core says (#92, #124). */
class LiveJamsTest {
    @Test
    fun aPrivateChatJamLeavesDiscoverAsSoonAsItsHostEndsIt() = runTest {
        val now = 1_000_000_000L
        val d = StandardTestDispatcher(testScheduler)
        val b = FakeBackend({ now }, dispatcher = d, startOnboarded = true, activityDispatcher = d)
        val maya = b.feedOf("maya")
        val seen = ArrayList<List<LiveJam>>()
        val job = Job()
        CoroutineScope(d + job).launch { LiveJams.flow(b, { now }, tick = false).collect { seen += it } }
        b.simulateJamInviteFrom(maya, "maya", "Friday night")
        advanceTimeBy(100)
        val offered = seen.last().single()

        // Maya ends it: the core says only that our chat changed.
        b.simulateJamEndedBy(maya, "maya", offered.id)
        advanceTimeBy(100)
        assertEquals("not offered once it ended", emptyList<LiveJam>(), seen.last())
        job.cancel()
    }
}
