package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.call.OngoingGroupCall
import social.hop.data.model.Conversation
import social.hop.data.model.LiveJam
import social.hop.data.model.LiveJamKind
import social.hop.data.model.Profile
import social.hop.ui.discover.LiveCall
import social.hop.ui.discover.LiveItem
import social.hop.ui.discover.LiveNow
import social.hop.ui.discover.LiveNowCopy
import social.hop.ui.discover.StartJam

/** profile (#97): Live now: one card per live thing, nobody twice, and the Jam start sheet's chat list. */
class LiveNowTest {
    private val maya = TestData.person("maya", "Maya Lin")
    private val theo = TestData.person("theo", "Theo Park")
    private val ama = TestData.person("ama", "Ama Mensah")
    private val fern = TestData.person("fern", "Fern Okafor")
    private val ines = TestData.person("ines", "Ines Duarte")
    private val me = TestData.person("me", "Me Myself", hop = 0)

    private fun call(vararg who: Profile, video: Boolean = true) = LiveCall(OngoingGroupCall("g1", "s", video, who.toList(), 0, true), "Sunday ride")

    private fun jam(id: String, host: Profile, vararg listeners: Profile, kind: LiveJamKind = LiveJamKind.Personal, now: String? = "Dreams · Fleetwood Mac") =
        LiveJam(id, "Jam", now, listOf(host) + listeners, host, kind, if (kind == LiveJamKind.Group) "grp" else "", if (kind == LiveJamKind.Group) "Kiln Fridays" else null, "inv-$id")

    @Test
    fun callsComeFirstThenTheBusiestJams() {
        val items = LiveNow.items(listOf(call(maya, theo)), listOf(jam("a", fern), jam("b", ines, ama, theo)), me.feed)
        assertEquals(listOf("call-g1", "jam-b", "jam-a"), items.map { it.key })
    }

    @Test
    fun myOwnJamIsListedFirstAndRepeatsAreLeftOut() {
        // 0.9.1: my own Jam was left out, so one I'd left had no way back in.
        val items = LiveNow.items(emptyList(), listOf(jam("b", fern, ama, theo), jam("a", me, maya), jam("b", fern)), me.feed)
        assertEquals(listOf("jam-a", "jam-b"), items.map { it.key })
        val mine = (items.first() as LiveItem.Jam).jam
        assertTrue(mine.mine)
        assertEquals("Your Jam", LiveNowCopy.jamTitle(mine))
        assertEquals("Rejoin", LiveNowCopy.action(mine))
        // The one I'm in comes first of all.
        val inFern = jam("b", fern, me).copy(joined = true)
        assertEquals(listOf("jam-b", "jam-a"), LiveNow.items(emptyList(), listOf(jam("a", me, maya), inFern), me.feed).map { it.key })
    }

    @Test
    fun myJamWords() {
        val mine = jam("a", me).copy(mine = true)
        assertEquals("Your Jam", LiveNowCopy.jamTitle(mine))
        assertEquals("Jam", LiveNowCopy.badge(mine))
        assertEquals("You're in it", LiveNowCopy.badge(mine.copy(joined = true)))
        assertEquals("Open", LiveNowCopy.action(mine.copy(joined = true)))
        val group = jam("g", me, kind = LiveJamKind.Group).copy(mine = true)
        assertEquals("Kiln Fridays", LiveNowCopy.jamTitle(group))
        assertEquals("Your Jam", LiveNowCopy.badge(group))
        assertEquals("Join", LiveNowCopy.action(jam("b", fern)))
        assertEquals("Jam", LiveNowCopy.badge(jam("b", fern)))
    }

    @Test
    fun aJamsTieBreakIsStable() {
        val a = LiveNow.items(emptyList(), listOf(jam("x", fern), jam("y", ines)), me.feed).map { it.key }
        val b = LiveNow.items(emptyList(), listOf(jam("y", ines), jam("x", fern)), me.feed).map { it.key }
        assertEquals(a, b)
    }

    @Test
    fun nobodyShowsTwice() {
        val items = LiveNow.items(listOf(call(maya)), listOf(jam("a", fern, ama)), me.feed)
        // Maya is in the call, Fern hosts the Jam, Ama listens: only Theo is left for the strip.
        assertEquals(listOf(theo), LiveNow.stillOnline(listOf(maya, theo, fern, ama, theo), items))
        assertEquals(emptyList<Profile>(), LiveNow.stillOnline(listOf(maya), items))
    }

    @Test
    fun aJamCardCountsItsHostOnce() {
        val j = jam("a", fern, ama)
        assertEquals(listOf(fern, ama), LiveItem.Jam(j).people)
        assertEquals(listOf(fern, ama), LiveItem.Jam(j.copy(listeners = listOf(ama, fern))).people)
        // Its host left; Ama is still in it.
        assertEquals(listOf(ama), LiveItem.Jam(j.copy(listeners = listOf(ama))).people)
    }

    @Test
    fun jamCardWords() {
        assertEquals("Fern's Jam", LiveNowCopy.jamTitle(jam("a", fern)))
        assertEquals("Kiln Fridays", LiveNowCopy.jamTitle(jam("a", ines, kind = LiveJamKind.Group)))
        assertEquals("Jam", LiveNowCopy.jamTitle(jam("a", ines, kind = LiveJamKind.Group).copy(groupName = null)))
        assertEquals("♪ Dreams · Fleetwood Mac", LiveNowCopy.nowPlaying(jam("a", fern)))
        assertEquals("Picking the first song", LiveNowCopy.nowPlaying(jam("a", fern, now = null)))
        assertEquals("Picking the first song", LiveNowCopy.nowPlaying(jam("a", fern, now = " ")))
        assertEquals("1 listening", LiveNowCopy.listening(1))
        assertEquals("3 listening", LiveNowCopy.listening(3))
        assertEquals("Video call", LiveNowCopy.kind(call(maya).call))
        assertEquals("Call", LiveNowCopy.kind(call(maya, video = false).call))
    }

    @Test
    fun liveNowSubtitle() {
        assertEquals("Calls and Jams you can join.", LiveNowCopy.subtitle(2, 0))
        assertEquals("Calls and Jams you can join, and friends connected to you.", LiveNowCopy.subtitle(1, 2))
        assertEquals("1 friend is connected to you right now.", LiveNowCopy.subtitle(0, 1))
    }

    @Test
    fun jamChatsAreMostRecentFirstWithoutGroupsILeft() {
        fun group(id: String, name: String, ts: Long?, member: Boolean = true) =
            social.hop.data.model.Group(id, name, listOf(maya), maya.feed, null, ts, 0, member)
        fun chat(p: Profile, ts: Long) = Conversation(p, "hi", ts, 0)
        val list = StartJam.choices(
            listOf(group("g1", "Sunday ride", 50), group("g2", "Old", 90, member = false), group("g3", "Quiet", null)),
            listOf(chat(maya, 80), chat(theo, 10), chat(fern, 20)),
            blocked = setOf(fern.feed),
        )
        assertEquals(listOf(maya.feed, "g1", theo.feed, "g3"), list.map { it.id })
        assertEquals(listOf(false, true, false, true), list.map { it.group })
    }
}
