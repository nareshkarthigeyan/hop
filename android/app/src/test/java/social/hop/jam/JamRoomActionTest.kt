package social.hop.jam

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import social.hop.data.HopBackend
import social.hop.data.fake.FakeBackend
import social.hop.data.model.HopEvent
import social.hop.data.model.HopException
import social.hop.data.model.JamCommand
import social.hop.data.model.JamTrackInput

/** What this phone shows after a room action: always what the room has. */
class JamRoomActionTest {
    private val now = 1_000_000_000L

    private fun TestScope.fake(): FakeBackend {
        val d = StandardTestDispatcher(testScheduler)
        return FakeBackend({ now }, dispatcher = d, startOnboarded = true, activityDispatcher = d)
    }

    private fun TestScope.manager(b: HopBackend, job: Job) =
        JamManager(b, CoroutineScope(StandardTestDispatcher(testScheduler) + job), clock = { now }).also { it.start() }

    @Test
    fun aRefusedPlayLeavesThisPhonePausedLikeTheRoom() = runTest {
        val fake = fake()
        fake.jamStart(fake.feedOf("maya"), "Friday")
        fake.jamCommand(JamCommand.Add(listOf(JamTrackInput("dQw4w9WgXcQ", "Never Gonna Give You Up", "Rick Astley", 213_000))))
        fake.jamCommand(JamCommand.Pause)
        val b = object : HopBackend by fake {
            override suspend fun jamCommand(command: JamCommand) {
                if (command == JamCommand.Play) throw HopException.Network("the host didn't answer")
                fake.jamCommand(command)
            }
        }
        val job = Job()
        val m = manager(b, job)
        advanceTimeBy(200)
        assertFalse(m.jam.value!!.playing)

        m.command(JamCommand.Play)
        advanceTimeBy(500)
        assertFalse("the room never played: neither does this phone", m.jam.value!!.playing)
        job.cancel()
    }

    @Test
    fun theEndOfAnEarlierRoomLeavesTheJamImInOpen() = runTest {
        val fake = fake()
        val late = MutableSharedFlow<HopEvent>(extraBufferCapacity = 8)
        val b = object : HopBackend by fake {
            override val events: Flow<HopEvent> = merge(fake.events, late)
        }
        val maya = fake.feedOf("maya")
        val job = Job()
        val m = manager(b, job)
        m.startJam(maya, "Friday")
        advanceTimeBy(200)
        val friday = m.jam.value!!.room
        m.leave(endForEveryone = false)
        advanceTimeBy(200)
        m.startJam(maya, "Saturday")
        advanceTimeBy(200)
        val saturday = m.jam.value!!.room

        // The core's word that Friday is over arrives only now.
        late.emit(HopEvent.JamEnded(friday, maya, "left"))
        advanceTimeBy(200)
        assertEquals("Saturday is still on", saturday, m.jam.value?.room)
        job.cancel()
    }
}
