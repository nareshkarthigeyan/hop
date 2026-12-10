package social.hop.data

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.model.HopEvent
import social.hop.data.model.HopException

class FriendRulesTest {
    @Test
    fun mapsFollowsToFriendStates() {
        assertEquals(FriendState.None, FriendRules.state(iFollow = false, followsMe = false))
        assertEquals(FriendState.Requested, FriendRules.state(iFollow = true, followsMe = false))
        assertEquals(FriendState.Incoming, FriendRules.state(iFollow = false, followsMe = true))
        assertEquals(FriendState.Friends, FriendRules.state(iFollow = true, followsMe = true))
        // A declined request reads as a stranger; declining never undoes a friendship.
        assertEquals(FriendState.None, FriendRules.state(iFollow = false, followsMe = true, declined = true))
        assertEquals(FriendState.Friends, FriendRules.state(iFollow = true, followsMe = true, declined = true))
    }

    @Test
    fun labelsAndConfirms() {
        assertEquals(listOf("Add friend", "Requested", "Accept", "Friends"), FriendState.entries.map(FriendRules::label))
        assertTrue(FriendRules.follows(FriendState.None))
        assertTrue(FriendRules.follows(FriendState.Incoming))
        assertFalse(FriendRules.follows(FriendState.Friends))
        assertFalse(FriendRules.follows(FriendState.Requested))
        assertEquals("Remove Aria as a friend?", FriendRules.confirm(FriendState.Friends, "Aria"))
        assertEquals("Cancel your friend request to Aria?", FriendRules.confirm(FriendState.Requested, "Aria"))
        assertNull(FriendRules.confirm(FriendState.None, "Aria"))
        assertNull(FriendRules.confirm(FriendState.Incoming, "Aria"))
        assertEquals("1 friend", FriendRules.count(1))
        assertEquals("3 friends", FriendRules.count(3))
    }

    @Test
    fun declinesHideRequestsUntilTheyRefollow() {
        val prefs = MemoryFriendPrefs()
        prefs.decline("@a")
        assertEquals(setOf("@a"), prefs.declined.value)
        // Still following me: the decline stays.
        prefs.keepDeclined(listOf("@a", "@b"))
        assertEquals(setOf("@a"), prefs.declined.value)
        // They unfollowed: forgotten, so a later follow is a fresh request.
        prefs.keepDeclined(listOf("@b"))
        assertEquals(emptySet<String>(), prefs.declined.value)
    }

    /** Prefs that "save" to a map, standing in for the DataStore. */
    private class SavingPrefs(val disk: MutableMap<String, Set<String>>) : MemoryFriendPrefs() {
        init {
            _declined.value = disk["declined"].orEmpty()
            loadNotified(disk["notified"].orEmpty())
        }
        override fun saved() {
            disk["declined"] = _declined.value
            disk["notified"] = notifiedLines()
        }
    }

    @Test
    fun declinesAndNudgeAlertsSurviveARestart() {
        val disk = HashMap<String, Set<String>>()
        SavingPrefs(disk).apply {
            decline("@a")
            setNudgeNotified("@b", 1_000L)
        }
        val again = SavingPrefs(disk)
        assertEquals(setOf("@a"), again.declined.value)
        assertEquals(1_000L, again.lastNudgeNotified("@b"))
        assertNull(again.lastNudgeNotified("@a"))
    }
}

class NudgeRulesTest {
    private val hour = NudgeRules.INTERVAL_MS

    @Test
    fun senderWaitsAnHour() {
        assertEquals(0, NudgeRules.waitMs(null, 5_000))
        assertEquals(hour, NudgeRules.waitMs(1_000, 1_000))
        assertEquals(0, NudgeRules.waitMs(1_000, 1_000 + hour))
        assertEquals("Nudge", NudgeRules.label(0))
        // 42 minutes and a bit rounds up.
        assertEquals("Nudged", NudgeRules.label(41 * 60_000L + 1))
        assertEquals("You can nudge again in 42 min", NudgeRules.waitText(41 * 60_000L + 1))
        assertEquals(null, NudgeRules.waitText(0))
        assertEquals("You can nudge again in 1 min", NudgeRules.waitText(1))
    }

    @Test
    fun receiverAlertsOncePerHourPerPerson() {
        val now = 10 * hour
        assertTrue(NudgeRules.shouldNotify(null, now, now))
        assertFalse(NudgeRules.shouldNotify(now - 10 * 60_000, now, now))
        assertTrue(NudgeRules.shouldNotify(now - hour, now, now))
        // An old nudge arriving late doesn't ring.
        assertFalse(NudgeRules.shouldNotify(null, now - hour - 1, now))
    }

    @Test
    fun texts() {
        assertEquals("Aria nudged you 👋", NudgeRules.notificationTitle("Aria"))
        assertEquals("Aria nudged you", NudgeRules.rowText(false, "Aria"))
        assertEquals("You nudged Aria", NudgeRules.rowText(true, "Aria"))
    }
}

class FakeBackendFriendsTest {
    private val dispatcher = StandardTestDispatcher()
    private var now = 1_765_190_000_000L
    private fun backend() = FakeBackend({ now }, dispatcher = dispatcher, startOnboarded = true)

    @Test
    fun friendsRequestsAndAccept() = runTest(dispatcher) {
        val b = backend()
        val me = b.me().feed
        val names = { l: List<social.hop.data.model.Profile> -> l.map { it.name.substringBefore(' ') }.toSet() }
        val friends = b.friends(me)
        assertTrue(names(friends).containsAll(setOf("Maya", "Theo", "Priya")))
        assertTrue(friends.all { it.iFollow && it.followsMe && !it.isMe })
        val count = b.friendsCount(me)!!
        assertEquals(friends.size, count)
        assertEquals(setOf("Kenji"), names(b.friendRequests()))
        val sent = b.friendRequestsSent()
        assertTrue("Jonas" in names(sent))
        assertTrue(sent.all { it.iFollow && !it.followsMe && !it.isMe })
        // Not within one hop: unknown.
        assertNull(b.friendsCount(b.feedOf("dana")))
        val kenji = b.feedOf("kenji")
        b.follow(kenji)
        assertTrue(b.friendRequests().isEmpty())
        assertEquals(count + 1, b.friendsCount(me))
        // Posts (or reposts) by me, friends and people I asked: never by people who only asked me.
        val home = b.friendsTimeline(200)
        assertTrue(home.isNotEmpty())
        assertTrue(home.all { (it.repostedBy ?: it.author).let { p -> p.isMe || p.iFollow } })
        // A request I sent shows their posts while it waits (they may not have seen it yet).
        val sentFeeds = sent.map { it.feed }.toSet()
        assertTrue(home.any { it.repostedBy == null && it.author.feed in sentFeeds })
    }

    @Test
    fun nudgesAreFriendsOnlyAndHourly() = runTest(dispatcher) {
        val b = backend()
        val maya = b.feedOf("maya")
        val ts = b.nudge(maya)
        assertEquals(ts, b.lastNudgeSent(maya))
        try {
            b.nudge(maya)
            fail("second nudge within the hour")
        } catch (e: HopException) {
            assertTrue(e.message.orEmpty().contains("60 min"))
        }
        try {
            b.nudge(b.feedOf("fern")) // requested, not a friend
            fail("nudged a non-friend")
        } catch (_: HopException) {
        }
        now += NudgeRules.INTERVAL_MS
        b.nudge(maya)
        val items = b.chatMessages(maya, 100).filter { it.nudge }
        assertEquals(2, items.size)
        assertTrue(items.all { it.fromMe && it.text.isNullOrEmpty() })
    }

    @Test
    fun anIncomingNudgeIsAnEventAndARow() = runTest(dispatcher) {
        val b = backend()
        val maya = b.feedOf("maya")
        val events = mutableListOf<HopEvent>()
        val job = backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) { b.events.collect { events += it } }
        b.simulateNudgeFrom(maya)
        testScheduler.advanceUntilIdle()
        assertTrue(events.any { it is HopEvent.Nudged && it.fromFeed == maya })
        assertTrue(b.chatMessages(maya, 100).any { it.nudge && !it.fromMe })
        job.cancel()
    }
}
