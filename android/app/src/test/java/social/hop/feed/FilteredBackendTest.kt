package social.hop.feed

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import social.hop.call.CallManager
import social.hop.data.feed.BlockList
import social.hop.data.feed.FeedLocalStore
import social.hop.data.feed.FilteredBackend
import social.hop.data.fake.FakeBackend
import social.hop.data.model.HopEvent
import social.hop.data.model.HopException

@OptIn(ExperimentalCoroutinesApi::class)
class FilteredBackendTest {
    private val dispatcher = StandardTestDispatcher()
    private var now = 1_765_190_000_000L
    private val clock = { now }
    private val fake = FakeBackend(clock, dispatcher = dispatcher, startOnboarded = true, activityDispatcher = dispatcher)
    private val local = FeedLocalStore()
    private val backend = FilteredBackend(fake, local)

    @After
    fun clearBlocks() {
        BlockList.blocked = emptySet()
    }

    @Test
    fun blockingHidesPostsNotificationsAndMessages() = runTest(dispatcher) {
        val maya = fake.feedOf("maya")
        assertTrue(backend.homeTimeline(50).any { it.author.feed == maya })
        assertTrue(backend.notifications(100).any { it.actor.feed == maya })
        assertTrue(backend.conversations().any { it.peer.feed == maya })
        local.block(maya)
        assertFalse(backend.homeTimeline(50).any { it.author.feed == maya || it.repostedBy?.feed == maya })
        assertFalse(backend.notifications(100).any { it.actor.feed == maya })
        assertFalse(backend.notificationsGrouped(100).any { g -> g.actors.any { it.feed == maya } })
        assertFalse(backend.conversations().any { it.peer.feed == maya })
        assertTrue(backend.messages(maya, 50).isEmpty())
        assertTrue(backend.postsBy(maya, 20).isEmpty())
        // The unfiltered backend still has everything: blocking is local and publishes nothing.
        assertTrue(fake.homeTimeline(50).any { it.author.feed == maya })
        assertFalse(fake.profile(maya).blocked)
    }

    @Test
    fun mutedWordsHidePostsAndUnmutingBringsThemBack() = runTest(dispatcher) {
        val before = backend.homeTimeline(50)
        val word = before.first { !it.author.isMe && it.poll == null && it.text!!.contains(Regex("\\bhop\\b", RegexOption.IGNORE_CASE)) }
        local.addMutedWord("HOP")
        val after = backend.homeTimeline(50)
        assertNull(after.firstOrNull { it.id == word.id })
        assertTrue("my own posts stay", after.filter { it.author.isMe }.size == before.filter { it.author.isMe }.size)
        local.removeMutedWord("HOP")
        assertNotNull(backend.homeTimeline(50).firstOrNull { it.id == word.id })
    }

    @Test
    fun filteredPagesAreToppedUpSoPagingContinues() = runTest(dispatcher) {
        val all = fake.homeTimeline(200)
        val maya = fake.feedOf("maya")
        local.block(maya)
        val visible = all.filterNot { it.author.feed == maya || it.repostedBy?.feed == maya || it.quote?.author?.feed == maya }
        val page = backend.homeTimeline(5)
        assertTrue("a full page despite the hidden rows", page.size >= 5)
        assertEquals(visible.take(5).map { it.rowKey }, page.take(5).map { it.rowKey })
    }

    @Test
    fun listChangesRefreshScreens() = runTest(dispatcher) {
        val events = mutableListOf<HopEvent>()
        val job = launch { backend.events.take(3).toList(events) }
        runCurrent()
        local.addMutedWord("x")
        runCurrent()
        job.join()
        assertTrue(HopEvent.TimelineChanged in events)
        assertTrue(HopEvent.NotificationsChanged in events)
    }

    @Test
    fun blockedCallersNeverRing() = runTest(dispatcher) {
        val calls = CallManager(null, fake, backgroundScope, clock)
        calls.start()
        runCurrent()
        local.block(fake.feedOf("maya"))
        fake.simulateIncomingCall("maya")
        runCurrent()
        assertNull(calls.state.value)
        assertNull("the call was declined", fake.currentCallId())
        local.unblock(fake.feedOf("maya"))
        fake.simulateIncomingCall("maya")
        runCurrent()
        assertNotNull(calls.state.value)
    }

    @Test
    fun pollsVoteChangeAndEnd() = runTest(dispatcher) {
        val p = backend.postPoll("Lunch?", listOf("Ramen", " Tacos "), 3600)
        val poll = p.poll!!
        assertEquals(listOf("Ramen", "Tacos"), poll.options)
        assertTrue(p.text!!.contains("2. Tacos"))
        assertEquals(1, backend.votePoll(p.id, 0).poll!!.counts[0])
        val changed = backend.votePoll(p.id, 1).poll!!
        assertEquals(listOf(0, 1), changed.counts)
        assertEquals(1, changed.myVote)
        fake.simulateVote("kenji", p.id, 1)
        assertEquals(listOf(0, 2), backend.thread(p.id).post.poll!!.counts)
        now += 3_600_001
        val ended = backend.thread(p.id).post.poll!!
        assertTrue(ended.ended)
        fake.simulateVote("theo", p.id, 0)
        assertEquals("late votes don't count", listOf(0, 2), backend.thread(p.id).post.poll!!.counts)
        try {
            backend.votePoll(p.id, 0)
            fail()
        } catch (e: HopException.Invalid) {
            assertTrue(e.message!!.contains("ended"))
        }
        try {
            backend.postPoll("q", listOf("only"), 3600)
            fail()
        } catch (_: HopException.Invalid) {
        }
    }

    @Test
    fun demoNetworkHasAPoll() = runTest(dispatcher) {
        val poll = backend.homeTimeline(100).firstNotNullOf { it.poll }
        assertEquals(3, poll.options.size)
        assertTrue(poll.totalVotes > 0)
        assertNull(poll.myVote)
        assertEquals(poll.counts.sum(), poll.totalVotes)
        assertEquals(true, backend.homeTimeline(100).first { it.poll != null }.text?.startsWith(poll.question))
    }
}
