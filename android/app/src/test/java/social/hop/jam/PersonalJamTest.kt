package social.hop.jam

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.model.FriendJam
import social.hop.data.model.HopException
import social.hop.data.model.JamTrack
import social.hop.data.model.JamTrackInput
import social.hop.data.model.Profile
import social.hop.ui.jam.FriendJamCopy

/** #92: personal Jams, friends seeing them, and the words for them. */
class PersonalJamTest {
    private fun backend(scheduler: kotlinx.coroutines.test.TestCoroutineScheduler): FakeBackend {
        val d = StandardTestDispatcher(scheduler)
        return FakeBackend({ 1_000_000L }, dispatcher = d, startOnboarded = true, activityDispatcher = d)
    }

    @Test
    fun aPersonalJamHasNoChat() = runTest {
        val b = backend(testScheduler)
        val j = b.jamStartPersonal("  Late night  ", friendsCanJoin = true, showToFriends = true)
        assertEquals("Late night", j.title)
        assertEquals("", j.chat)
        assertTrue(j.personal)
        assertTrue(j.amHost)
        b.jamLeave(endForEveryone = true)
        assertNull(b.jamCurrent())
    }

    @Test
    fun friendsSeeAndJoin() = runTest {
        val b = backend(testScheduler)
        val maya = b.feedOf("maya")
        b.simulateFriendJam(maya, "Sunday", JamTrackInput("CCHdMIEGaaM", "Get Lucky", "Daft Punk", 248_000))
        val seen = b.friendsJams().single()
        assertEquals(maya, seen.host.feed)
        assertEquals("Get Lucky", seen.track!!.title)
        assertTrue(seen.canJoin)
        assertFalse(seen.joined)
        val j = b.jamJoinFriend(maya)
        assertTrue(j.personal)
        assertEquals(maya, j.host.feed)
        assertEquals("Get Lucky", j.currentTrack!!.title)
        assertTrue(b.friendsJams().single().joined)
    }

    @Test
    fun aJamFriendsCantJoinIsOnlyShown() = runTest {
        val b = backend(testScheduler)
        val maya = b.feedOf("maya")
        b.simulateFriendJam(maya, "Focus", JamTrackInput("CCHdMIEGaaM", "Get Lucky", "Daft Punk"), canJoin = false)
        assertFalse(b.friendsJams().single().canJoin)
        val e = runCatching { b.jamJoinFriend(maya) }.exceptionOrNull()
        assertTrue(e is HopException.Invalid)
        b.simulateFriendJam(maya, "Focus", null)
        assertTrue(b.friendsJams().isEmpty())
    }

    @Test
    fun liveJamsListFriendsAndGroups() = runTest {
        val b = backend(testScheduler)
        val maya = b.feedOf("maya")
        val kenji = b.feedOf("kenji")
        b.simulateFriendJam(maya, "Sunday", JamTrackInput("CCHdMIEGaaM", "Get Lucky", "Daft Punk"))
        b.simulateFriendJam(kenji, "Focus", JamTrackInput("CCHdMIEGaaM", "Weightless", "Marconi Union"), canJoin = false)
        val g = b.createGroup("Band", listOf(maya))
        b.jamStart(g.id, "Practice")
        val live = LiveJams.read(b, 1_000_000L)
        val personal = live.single { it.kind == social.hop.data.model.LiveJamKind.Personal }
        assertEquals(maya, personal.inviteId)
        assertEquals("", personal.chatId)
        assertEquals("Get Lucky · Daft Punk", personal.nowPlaying)
        val group = live.single { it.kind == social.hop.data.model.LiveJamKind.Group }
        assertEquals(g.id, group.chatId)
        assertEquals("Band", group.groupName)
        assertEquals("Practice", group.title)
        assertTrue(b.personalJams)
    }

    @Test
    fun liveJamsListAJamInMyChatWithAFriend() = runTest {
        // #124: a Jam started in a private chat never reached Discover (only groups were read).
        val b = backend(testScheduler)
        val maya = b.feedOf("maya")
        val invite = b.simulateJamInviteFrom(maya, "maya", "Friday night")
        val live = LiveJams.read(b, 1_000_000L)
        val chat = live.single { it.kind == social.hop.data.model.LiveJamKind.Chat }
        assertEquals(maya, chat.chatId)
        assertEquals(invite, chat.inviteId)
        assertEquals(maya, chat.host.feed)
        assertEquals("Friday night", chat.title)
    }

    private fun p(feed: String, name: String, me: Boolean = false) =
        Profile(feed, name.lowercase(), name, null, null, ByteArray(32), if (me) 0 else 1, 0, 0, 0, isMe = me, iFollow = true, followsMe = true, blocked = false)

    private fun jam(listeners: List<Profile>, track: JamTrack? = null, playing: Boolean = true, canJoin: Boolean = true, joined: Boolean = false) =
        FriendJam("r", listeners.first(), "Jam", track, playing, listeners, canJoin, joined, 0, 0)

    @Test
    fun theWords() {
        val maya = p("@m", "Maya")
        val sam = p("@s", "Sam")
        val kai = p("@k", "Kai")
        val me = p("@me", "Me", me = true)
        val t = JamTrack(0, "CCHdMIEGaaM", "Get Lucky", "Daft Punk", 0, maya)
        assertEquals("Maya", FriendJamCopy.who(jam(listOf(maya))))
        assertEquals("is in a Jam", FriendJamCopy.verb(jam(listOf(maya))))
        assertEquals("Maya and Sam", FriendJamCopy.who(jam(listOf(maya, sam))))
        assertEquals("are in a Jam", FriendJamCopy.verb(jam(listOf(maya, sam))))
        assertEquals("Maya and 2 others", FriendJamCopy.who(jam(listOf(maya, sam, kai, me))))
        assertEquals("is in a Jam with you", FriendJamCopy.verb(jam(listOf(maya, me), joined = true)))
        assertEquals("Picking what plays first", FriendJamCopy.playing(jam(listOf(maya))))
        assertEquals("Get Lucky · Daft Punk", FriendJamCopy.playing(jam(listOf(maya), t)))
        assertEquals("Paused · Get Lucky · Daft Punk", FriendJamCopy.playing(jam(listOf(maya), t, playing = false)))
        assertEquals("Join", FriendJamCopy.action(jam(listOf(maya))))
        assertEquals("Open", FriendJamCopy.action(jam(listOf(maya), joined = true)))
        assertNull(FriendJamCopy.action(jam(listOf(maya), canJoin = false)))
    }

    @Test
    fun theWordsForMine() {
        val maya = p("@m", "Maya Lin")
        val sam = p("@s", "Sam")
        val me = p("@me", "Me", me = true)
        assertTrue(jam(listOf(me)).mine)
        assertFalse(jam(listOf(maya, me)).mine)
        assertEquals("Your Jam", FriendJamCopy.who(jam(listOf(me), joined = true)))
        assertEquals("· you're in it", FriendJamCopy.verb(jam(listOf(me, maya), joined = true)))
        assertEquals("Open", FriendJamCopy.action(jam(listOf(me, maya), joined = true)))
        // Left it, others still in: who's there, and Rejoin.
        assertEquals("· Maya is in it", FriendJamCopy.verb(FriendJam("r", me, "Jam", null, true, listOf(maya), true, false, 0, 0)))
        assertEquals("· 2 are in it", FriendJamCopy.verb(FriendJam("r", me, "Jam", null, true, listOf(maya, sam), true, false, 0, 0)))
        assertEquals("Rejoin", FriendJamCopy.action(FriendJam("r", me, "Jam", null, true, listOf(maya), true, false, 0, 0)))
    }

    @Test
    fun liveJamsListMyOwnPersonalJam() = runTest {
        // 0.9.1: my public Jam showed on friends' Discover but not mine, so after leaving it I couldn't get back in.
        val b = backend(testScheduler)
        val me = b.me().feed
        val maya = b.feedOf("maya")
        b.simulateFriendJam(maya, "Sunday", JamTrackInput("CCHdMIEGaaM", "Get Lucky", "Daft Punk"))
        b.jamStartPersonal("Mine", friendsCanJoin = false, showToFriends = true)
        val live = LiveJams.read(b, 1_000_000L)
        val mine = live.single { it.mine }
        assertEquals(social.hop.data.model.LiveJamKind.Personal, mine.kind)
        assertTrue(mine.joined)
        assertEquals(me, mine.inviteId)
        // Friends can't join it, but it's still listed for me.
        assertEquals(2, live.size)
        assertFalse(live.single { it.host.feed == maya }.mine)
    }

    @Test
    fun liveJamsKeepMyJamAfterILeftWhileOthersAreIn() = runTest {
        val b = backend(testScheduler)
        val me = b.me().feed
        val maya = b.feedOf("maya")
        // My Jam with Maya still in it, I'm out (what the core lists after I leave).
        b.simulateFriendJam(me, "Mine", JamTrackInput("CCHdMIEGaaM", "Get Lucky", "Daft Punk"), others = listOf(maya))
        val left = LiveJams.read(b, 1_000_000L).single()
        assertTrue(left.mine)
        assertFalse(left.joined)
        assertEquals("Rejoin", social.hop.ui.discover.LiveNowCopy.action(left))
        assertEquals("Your Jam", social.hop.ui.discover.LiveNowCopy.jamTitle(left))
        // Back in from the list.
        b.jamJoinFriend(left.inviteId)
        val back = LiveJams.read(b, 1_000_000L).single()
        assertTrue(back.joined)
        assertEquals("You're in it", social.hop.ui.discover.LiveNowCopy.badge(back))
        // It ends: gone.
        b.simulateFriendJam(me, "Mine", null)
        b.jamLeave(endForEveryone = true)
        assertTrue(LiveJams.read(b, 1_000_000L).isEmpty())
    }

    @Test
    fun myJamFriendsCantJoinOffersRejoinOnHomeAsOnDiscover() = runTest {
        val b = backend(testScheduler)
        val me = b.me().feed
        val maya = b.feedOf("maya")
        // My Jam, friends can't join it, Maya still in it (I left): I can go back in.
        b.simulateFriendJam(me, "Mine", JamTrackInput("CCHdMIEGaaM", "Get Lucky", "Daft Punk"), others = listOf(maya), canJoin = false)
        val home = b.friendsJams().single()
        val discover = LiveJams.read(b, 1_000_000L).single()
        assertEquals("Rejoin", social.hop.ui.discover.LiveNowCopy.action(discover))
        assertEquals("Rejoin", FriendJamCopy.action(home))
        assertEquals(home.room, b.jamJoinFriend(me).room)
    }

    @Test
    fun liveJamsListMyOwnGroupAndChatJams() = runTest {
        val b = backend(testScheduler)
        val maya = b.feedOf("maya")
        val g = b.createGroup("Band", listOf(maya))
        b.jamStart(g.id, "Practice")
        val group = LiveJams.read(b, 1_000_000L).single { it.kind == social.hop.data.model.LiveJamKind.Group }
        assertTrue(group.mine)
        assertTrue(group.joined)
        assertEquals("You're in it", social.hop.ui.discover.LiveNowCopy.badge(group))
        b.jamLeave(endForEveryone = true)
        b.jamStart(maya, "Us two")
        val chat = LiveJams.read(b, 1_000_000L).single { it.kind == social.hop.data.model.LiveJamKind.Chat }
        assertTrue(chat.mine)
        assertTrue(chat.joined)
        assertEquals("Your Jam", social.hop.ui.discover.LiveNowCopy.jamTitle(chat))
    }
}
