package social.hop.service

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import social.hop.data.HopBackend
import social.hop.data.fake.FakeBackend
import social.hop.data.model.LinkHealth
import social.hop.service.NetworkWatchdog.Action

/** reconnect (#124): the watchdog's escalation and rate limits, on a fake clock. */
class NetworkWatchdogTest {
    private val dispatcher = StandardTestDispatcher()
    private var now = 1_000_000L

    private class Node(inner: FakeBackend) : HopBackend by inner {
        var health: LinkHealth? = STUCK
        var nudges = 0
        var restarts = 0
        /** What the next restart brings back. */
        var afterRestart: LinkHealth? = STUCK
        override suspend fun linkHealth(): LinkHealth? = health
        override suspend fun networkChanged() { nudges++ }
        override suspend fun restartNetwork() {
            restarts++
            health = afterRestart
        }
    }

    private val node = Node(FakeBackend(clock = { now }, dispatcher = dispatcher, activityDispatcher = dispatcher))
    private var network = true
    private val logs = mutableListOf<String>()
    private val dog = NetworkWatchdog(node, hasNetwork = { network }, clock = { now }, log = { logs += it })

    /** Advances the clock in check-sized steps, checking each time; returns the actions taken. */
    private suspend fun run(ms: Long, every: Long = 5_000): List<Action> {
        val out = mutableListOf<Action>()
        var t = 0L
        while (t < ms) {
            now += every
            t += every
            val a = dog.check()
            if (a != Action.None) out += a
        }
        return out
    }

    @Test
    fun aHealthyNodeIsLeftAlone() = runTest(dispatcher) {
        node.health = LinkHealth(relayConnected = true, peers = 0, pubs = 1, pubConnected = true)
        assertEquals(emptyList<Action>(), run(10 * 60_000))
        node.health = LinkHealth(relayConnected = false, peers = 2, pubs = 1, pubConnected = true)
        assertEquals(emptyList<Action>(), run(10 * 60_000))
        assertEquals(0, node.nudges)
        assertEquals(0, node.restarts)
    }

    @Test
    fun stuckWithANetworkNudgesThenRestarts() = runTest(dispatcher) {
        dog.check() // starts watching
        assertEquals(emptyList<Action>(), run(10_000))
        assertEquals("nudged after ~15 s", listOf(Action.Nudged), run(5_000))
        assertEquals(1, node.nudges)
        assertEquals(emptyList<Action>(), run(10_000))
        assertEquals("restarted ~15 s after the nudge", listOf(Action.Restarted), run(5_000))
        assertEquals(1, node.restarts)
    }

    @Test
    fun aNudgeThatWorksNeedsNoRestart() = runTest(dispatcher) {
        dog.check()
        assertEquals(listOf(Action.Nudged), run(15_000))
        node.health = LinkHealth(relayConnected = true, peers = 1, pubs = 1, pubConnected = true)
        assertEquals(emptyList<Action>(), run(10 * 60_000))
        assertEquals(0, node.restarts)
    }

    @Test
    fun aRestartThatWorksEndsIt() = runTest(dispatcher) {
        node.afterRestart = LinkHealth(relayConnected = true, peers = 1, pubs = 1, pubConnected = true)
        dog.check()
        assertEquals(listOf(Action.Nudged, Action.Restarted), run(30_000))
        assertEquals(emptyList<Action>(), run(30 * 60_000))
        assertEquals(1, node.restarts)
    }

    @Test
    fun noNetworkMeansNothingToHeal() = runTest(dispatcher) {
        network = false
        assertEquals(emptyList<Action>(), run(60 * 60_000))
        assertEquals(0, node.nudges)
        assertEquals(0, node.restarts)
        // The network comes back but the node does not: the clock starts then.
        network = true
        assertEquals(emptyList<Action>(), run(10_000))
        assertEquals(listOf(Action.Nudged), run(10_000))
    }

    @Test
    fun aStoppedNodeIsNotRestarted() = runTest(dispatcher) {
        node.health = null
        assertEquals(emptyList<Action>(), run(60 * 60_000))
        assertEquals(0, node.restarts)
    }

    @Test
    fun restartsAreRateLimitedAndBackOff() = runTest(dispatcher) {
        // Stuck for good, with a working network (a broken network Android calls validated).
        dog.check()
        val times = mutableListOf<Long>()
        repeat(6 * 3600 / 5) { // six hours of checks every 5 s
            now += 5_000
            if (dog.check() == Action.Restarted) times += now
        }
        val gaps = times.zipWithNext { a, b -> (b - a) / 1000 }
        // First at ~30 s, then never closer than 2 min, doubling, capped at 30 min.
        assertEquals(true, gaps.all { it >= 120 })
        assertEquals(listOf(120L, 240L, 480L, 960L), gaps.take(4).map { roundTo5(it) })
        assertEquals(true, gaps.drop(4).all { roundTo5(it) == 1800L })
        // Six hours stuck cost few restarts.
        assertEquals(true, times.size <= 16)
    }

    @Test
    fun recoveryResetsTheBackOff() = runTest(dispatcher) {
        dog.check()
        run(30_000) // restart 1
        run(2 * 60_000 + 30_000) // restart 2 (2 min later)
        assertEquals(2, node.restarts)
        node.health = LinkHealth(relayConnected = true, peers = 1, pubs = 1, pubConnected = true)
        run(60_000)
        // Stuck again much later: the next restart waits only the minimum again.
        node.health = STUCK
        now += 60 * 60_000
        dog.check()
        assertEquals(listOf(Action.Nudged, Action.Restarted), run(30_000))
        assertEquals(3, node.restarts)
    }

    @Test
    fun aMissingPubIsNudgedButNeverRestarted() = runTest(dispatcher) {
        node.health = LinkHealth(relayConnected = true, peers = 0, pubs = 1, pubConnected = false)
        val actions = run(10 * 60_000)
        assertEquals(true, actions.all { it == Action.Nudged })
        // Once a minute at most.
        assertEquals(true, actions.size in 8..10)
        assertEquals(0, node.restarts)
    }

    @Test
    fun everyNetworkEventReachesTheCore() = runTest(dispatcher) {
        // A new default network and its validation a moment later both count:
        // the core folds bursts itself.
        dog.networkEvent("available")
        now += 100
        dog.networkEvent("validated")
        assertEquals(2, node.nudges)
        assertEquals(0, node.restarts)
    }

    private fun roundTo5(s: Long) = (s + 2) / 5 * 5

    private companion object {
        val STUCK = LinkHealth(relayConnected = false, peers = 0, pubs = 1, pubConnected = false)
    }
}
