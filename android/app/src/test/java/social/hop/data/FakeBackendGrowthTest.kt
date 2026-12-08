package social.hop.data

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.fake.FakeBackend

/** growth: the demo network's "How reachable am I". */
class FakeBackendGrowthTest {
    private val dispatcher = StandardTestDispatcher()
    private var now = 1_765_190_000_000L
    private fun backend() = FakeBackend({ now }, dispatcher = dispatcher, startOnboarded = true)

    @Test
    fun healthReportsReachAndPubs() = runTest(dispatcher) {
        val b = backend()
        val offline = b.networkHealth()
        assertEquals(0, offline.peers)
        assertTrue(offline.pubs.none { it.connected })
        assertEquals(b.me().followingCount, offline.following)
        assertTrue(offline.friendsOfFriends > 0)

        b.start()
        val online = b.networkHealth()
        assertTrue(online.online && online.peers > 0)
        assertTrue(online.pubs.any { it.connected && it.lastSyncMs != null })
    }

    @Test
    fun latestPostReachesThePubAfterAMoment() = runTest(dispatcher) {
        val b = backend()
        b.start()
        b.post("hello from the share sheet")
        val fresh = b.networkHealth()
        assertEquals(now, fresh.latestPostTs)
        assertEquals(0, fresh.latestPostPubs)
        now += FakeBackend.FAKE_PUB_DELAY_MS
        assertEquals(1, b.networkHealth().latestPostPubs)
    }
}
