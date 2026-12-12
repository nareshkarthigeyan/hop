package social.hop.jam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.ChatItem
import social.hop.data.model.JamInvite
import social.hop.data.model.Profile

/** One Jam per chat: which invite the bar shows, and when starting joins instead. */
class JamChatsTest {
    private val alex = Profile(
        feed = "@alex", handle = "alex", generatedName = "Alex", displayName = "Alex", bio = null,
        avatarSeed = ByteArray(32), hop = 1, followingCount = 0, followersCount = 0, postsCount = 0,
        isMe = false, iFollow = true, followsMe = true, blocked = false,
    )

    private fun msg(id: String) = ChatItem(id, alex, false, 0, "hi")
    private fun card(id: String, ended: Boolean) =
        msg(id).copy(text = null, jam = JamInvite("c", "room$id", "Jam $id", alex, ended = ended, joined = false))

    @Test
    fun theNewestLiveInviteIsTheChatsJam() {
        assertNull(JamChats.active(listOf(msg("1"), card("2", ended = true))))
        assertEquals("3", JamChats.active(listOf(card("1", false), msg("2"), card("3", false), msg("4")))?.id)
        // A newer Jam that ended supersedes an older one still marked live.
        assertNull(JamChats.active(listOf(card("1", false), card("2", ended = true))))
    }

    @Test
    fun aJamMadePrivateIsNotTheChatsJam() {
        val private = card("2", false).let { it.copy(jam = it.jam!!.copy(isPrivate = true)) }
        assertNull("#130: it can't be joined from here", JamChats.active(listOf(card("1", false), private)))
        assertEquals("3", JamChats.active(listOf(private, card("3", false)))?.id)
    }

    @Test
    fun startingJoinsUnlessItEnded() {
        assertTrue(JamChats.startInstead("this Jam has ended", mine = false))
        assertFalse("a host out of reach may come back", JamChats.startInstead("couldn't reach this Jam. Try again in a moment", mine = false))
        assertTrue("my own old room nobody holds", JamChats.startInstead("couldn't reach this Jam. Try again in a moment", mine = true))
        assertFalse(JamChats.startInstead("this Jam is full", mine = true))
    }
}
