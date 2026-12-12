package social.hop.jam

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.model.JamCommand
import social.hop.data.model.JamTrackInput
import kotlin.random.Random

/** #129: shuffle is the room's, so every phone in it shows it the same and any of them can turn it off. */
class JamSharedModesTest {
    private class Room(val b: FakeBackend, val one: JamManager, val two: JamManager, val job: Job)

    /** Two phones' managers over the same room (demo mode), with [tracks] queued. */
    private fun TestScope.room(tracks: Int): Room {
        val d = StandardTestDispatcher(testScheduler)
        val b = FakeBackend({ 1_000_000L }, dispatcher = d, startOnboarded = true, activityDispatcher = d)
        val job = Job()
        val scope = CoroutineScope(d + job)
        val one = JamManager(b, scope, clock = { 1_000_000L })
        val two = JamManager(b, scope, clock = { 1_000_000L })
        scope.launch {
            b.jamStart(b.feedOf("maya"), "Friday")
            b.jamCommand(JamCommand.Add((1..tracks).map { JamTrackInput("video%06d".format(it), "Song $it", "") }))
            one.start()
            two.start()
        }
        advanceTimeBy(1_000)
        return Room(b, one, two, job)
    }

    @Test
    fun shuffleTurnedOnByOnePhoneIsOnForEveryoneAndAnyoneCanTurnItOff() = runTest {
        val r = room(tracks = 6)
        val before = r.b.jamCurrent()!!.queue.map { it.id }
        r.one.toggleShuffle(Random(7))
        advanceTimeBy(1_000)
        assertTrue(r.one.jam.value!!.shuffle)
        assertTrue("the other phone shows shuffle on too", r.two.jam.value!!.shuffle)
        assertTrue(r.b.jamCurrent()!!.queue.map { it.id } != before)

        // The other phone turns it off: the queue goes back to how it was before the shuffle.
        r.two.toggleShuffle(Random(8))
        advanceTimeBy(1_000)
        assertFalse(r.one.jam.value!!.shuffle)
        assertFalse(r.two.jam.value!!.shuffle)
        assertEquals(before, r.b.jamCurrent()!!.queue.map { it.id })
        r.job.cancel()
    }
}
