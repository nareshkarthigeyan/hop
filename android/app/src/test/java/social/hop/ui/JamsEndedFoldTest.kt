package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.ChatItem
import social.hop.data.model.JamInvite
import social.hop.jam.JamLog
import social.hop.ui.messages.ChatRow

/** Ended Jams in a chat fold into one quiet line; only the live one stays a card. */
class JamsEndedFoldTest {
    private val maya = TestData.person("maya")
    private fun msg(id: String, ts: Long) = ChatRow.Message(ChatItem(id, maya, false, ts, "hi"))
    private fun jam(id: String, ts: Long, ended: Boolean) =
        ChatRow.Message(ChatItem(id, maya, false, ts, null, jam = JamInvite("c", "r-$id", "Jam", maya, ended = ended, joined = false)))
    private fun log(ts: Long, songs: Int) = ChatRow.Jam(JamLog("l$ts", "c", "Jam", ts - 60_000, ts, emptyList(), songs))

    @Test
    fun consecutiveEndedJamsBecomeOneLine() {
        val rows = ChatRow.foldEndedJams(listOf(msg("a", 1), jam("j1", 2, true), log(3, 4), jam("j2", 4, true), msg("b", 5)))
        assertEquals(3, rows.size)
        val line = rows[1] as ChatRow.JamsEnded
        assertEquals(2, line.invites.size)
        assertEquals(1, line.logs.size)
        assertEquals(4L, line.ts)
    }

    @Test
    fun aMessageBetweenEndedJamsSplitsThem() {
        val rows = ChatRow.foldEndedJams(listOf(jam("j1", 1, true), msg("a", 2), jam("j2", 3, true)))
        assertEquals(3, rows.size)
        assertTrue(rows[0] is ChatRow.JamsEnded && rows[2] is ChatRow.JamsEnded)
    }

    @Test
    fun theLiveJamStaysACard() {
        val rows = ChatRow.foldEndedJams(listOf(jam("j1", 1, true), jam("live", 2, false)))
        assertEquals(2, rows.size)
        assertTrue(rows[1] is ChatRow.Message)
    }
}
