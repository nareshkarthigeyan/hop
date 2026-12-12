package social.hop.jam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.Jam
import social.hop.data.model.JamAction
import social.hop.data.model.JamControlMode
import social.hop.data.model.Profile

/** Who did what: the lines, a playlist's burst as one line, and joins / control from the room's changes. */
class JamActivityTest {
    private fun person(feed: String, name: String, me: Boolean = false) = Profile(
        feed = feed, handle = name.lowercase(), generatedName = name, displayName = name, bio = null,
        avatarSeed = ByteArray(32), hop = if (me) 0 else 1, followingCount = 0, followersCount = 0, postsCount = 0,
        isMe = me, iFollow = true, followsMe = true, blocked = false,
    )

    private val alex = person("@alex", "Alex")
    private val maya = person("@maya", "Maya")
    private val me = person("@me", "Me", me = true)

    private fun act(kind: String, by: Profile = maya, title: String? = null, count: Int = 0, pos: Long = 0) =
        JamActivity.of(JamAction(by, by.isMe, kind, title, count, pos))

    @Test
    fun linesSayWhoDidWhat() {
        assertEquals("Maya skipped to “Song”", act("next", title = "Song").text)
        assertEquals("Maya paused", act("paused").text)
        assertEquals("You removed “Song”", act("removed", me, "Song").text)
        assertEquals("Alex added 3 videos", act("added", alex, "One", 3).text)
        assertEquals("Alex added “One” to play next", act("added_next", alex, "One", 1).text)
        assertEquals("Maya shuffled up next", act("shuffled").text)
        assertEquals("Maya cleared the queue", act("cleared").text)
        assertEquals("Maya jumped to 1:05", act("seeked", pos = 65_000).text)
        assertEquals("Maya made this Jam private", act("private_on").text)
        assertEquals("You made this Jam public", act("private_off", me).text)
    }

    @Test
    fun aPlaylistIsOneLine() {
        val a = act("added", alex, "One", 200)
        val b = act("added", alex, "Two", 37)
        assertEquals("Alex added 237 videos", JamActivity.merge(a, b)!!.text)
        assertNull("someone else", JamActivity.merge(a, act("added", maya, "X", 1)))
        assertNull("something else", JamActivity.merge(a, act("paused", alex)))
    }

    @Test
    fun onlyOthersAreToastedAndNotTheirSeeks() {
        assertTrue(JamActivity.toasts(act("paused")))
        assertFalse(JamActivity.toasts(act("paused", me)))
        assertFalse(JamActivity.toasts(act("seeked")))
    }

    private fun jam(members: List<Profile>, control: JamControlMode = JamControlMode.Everyone, controllers: List<String> = emptyList()) = Jam(
        room = "r", chat = "c", title = "J", host = alex, amHost = false, members = members, queue = emptyList(), current = null,
        playing = false, positionMs = 0, atMs = 0, rev = 1, connected = true, control = control, controllers = controllers,
    )

    @Test
    fun joinsLeavesAndControlFromTheRoom() {
        val a = jam(listOf(alex, me))
        val b = jam(listOf(alex, me, maya))
        assertEquals(listOf("Maya joined"), JamActivity.diff(a, b).map { it.text })
        assertEquals(listOf("Maya left"), JamActivity.diff(b, a).map { it.text })
        val chosen = jam(listOf(alex, me, maya), JamControlMode.Chosen)
        assertEquals(listOf("Alex chose who controls playback"), JamActivity.diff(b, chosen).map { it.text })
        val given = jam(listOf(alex, me, maya), JamControlMode.Chosen, listOf("@maya"))
        assertEquals(listOf("Alex gave Maya control"), JamActivity.diff(chosen, given).map { it.text })
        assertEquals(listOf("Alex took back Maya's control"), JamActivity.diff(given, chosen).map { it.text })
    }
}
