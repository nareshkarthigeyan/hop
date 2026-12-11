package social.hop.ui.messages

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import social.hop.data.GameCard
import social.hop.data.GameRecords
import social.hop.data.GameType
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatAppKind
import social.hop.data.model.ChatItem
import social.hop.data.model.ChatTick
import social.hop.data.model.Profile

/** #124: game pings fold into one line per game; Seen sits under one message only. */
class GamePingsTest {
    private val me = "@me.ed25519"
    private val maya = "@maya.ed25519"
    private val sam = "@sam.ed25519"
    private val names = mapOf(maya to "Maya", sam to "Sam", me to "you")
    private var seq = 0L

    private fun profile(feed: String) = Profile(feed, "x.k4a3", names[feed] ?: "?", names[feed] ?: "?", null, ByteArray(32), 1, 0, 0, 0, isMe = feed == me, iFollow = true, followsMe = true, blocked = false)
    private fun rec(author: String, kind: Int, data: JSONObject, ts: Long) = ChatApp(author, author == me, ts, ++seq, kind, data.toString())
    private fun text(id: String, author: String, ts: Long, t: String, tick: ChatTick? = null) = ChatItem(id, profile(author), author == me, ts, t, tick = tick)
    private fun game(id: String, type: GameType, ts: Long, records: List<ChatApp>) = ChatItem(
        id, profile(me), true, ts, type.fallback("You"), appCard = ChatAppKind.GAME,
        apps = listOf(rec(me, ChatAppKind.GAME, JSONObject(GameCard(type).encode()), ts)) + records,
    )
    private fun ping(from: String, type: GameType, to: String?, ts: Long) = rec(from, ChatAppKind.GAME_MOVE, GameRecords.ping(type, to), ts)

    private fun rows(items: List<ChatItem>) = ChatThreadState(items = items, loading = false).rows

    @Test
    fun consecutivePingsFoldIntoOneLinePerGame() {
        val chess = game("chess", GameType.CHESS, 1_000, listOf(ping(maya, GameType.CHESS, me, 2_000), ping(maya, GameType.CHESS, me, 3_000), ping(maya, GameType.CHESS, me, 4_000), ping(maya, GameType.CHESS, me, 9_000)))
        val c4 = game("c4", GameType.C4, 1_500, listOf(ping(sam, GameType.C4, me, 3_500)))
        val items = listOf(chess, c4, text("hi", maya, 5_000, "hello"))
        val r = rows(items)
        // card, card, [chess ×3, c4 ×1] folded, the text, then a new run with the 4th chess ping.
        assertEquals(listOf("chess", "c4", "pings-", "pings-", "hi", "pings-"), r.map { if (it.key.startsWith("pings-")) "pings-" else it.key })
        val chessLine = r.filterIsInstance<ChatRow.GamePings>().first { it.card == "chess" }
        assertEquals(3, chessLine.pings.size)
        assertEquals("Maya pinged you 3 times", pingText(chessLine.pings, me, names, null))
        assertEquals("Sam pinged you", pingText(r.filterIsInstance<ChatRow.GamePings>().first { it.card == "c4" }.pings, me, names, null))
    }

    @Test
    fun theFoldedLineKeepsItsKeyAsPingsArrive() {
        val one = rows(listOf(game("g", GameType.TTT, 1_000, listOf(ping(maya, GameType.TTT, me, 2_000))))).last().key
        seq = 0
        val two = rows(listOf(game("g", GameType.TTT, 1_000, listOf(ping(maya, GameType.TTT, me, 2_000), ping(maya, GameType.TTT, me, 3_000))))).last().key
        assertEquals(one, two)
    }

    @Test
    fun oldTextPingsReadAsPingsOfTheGameAbove() {
        val items = listOf(
            game("g", GameType.TTT, 1_000, emptyList()),
            text("p1", maya, 2_000, GameNotices.LEGACY_PING),
            text("p2", maya, 3_000, GameNotices.LEGACY_PING),
        )
        val line = rows(items).filterIsInstance<ChatRow.GamePings>().single()
        assertEquals("g", line.card)
        assertEquals("Maya pinged you 2 times", pingText(line.pings, me, names, peer = maya))
        // With no game above, it stays a message.
        assertEquals(listOf("p1"), rows(listOf(text("p1", maya, 2_000, GameNotices.LEGACY_PING))).map { it.key })
    }

    @Test
    fun pingWording() {
        fun n(from: String, to: String?) = GameNotice("g", GameType.CHESS, from, from == me, to, 0, "k${seq++}")
        assertEquals("You pinged Maya 2 times", pingText(listOf(n(me, maya), n(me, maya)), me, names, null))
        assertEquals("Maya pinged Sam", pingText(listOf(n(maya, sam)), me, names, null))
        assertEquals("Maya asked for a player 2 times", pingText(listOf(n(maya, GameRecords.ANYONE), n(maya, GameRecords.ANYONE)), me, names, null))
        assertEquals("Maya and Sam pinged you 2 times", pingText(listOf(n(maya, me), n(sam, me)), me, names, null))
        assertEquals("Maya sent 2 pings", pingText(listOf(n(maya, null), n(maya, null)), me, names, null))
    }

    @Test
    fun aLeaveShowsAsALine() {
        val leave = rec(maya, ChatAppKind.GAME_MOVE, GameRecords.leave(GameType.TTT), 3_000)
        val g = game("g", GameType.TTT, 1_000, listOf(rec(me, ChatAppKind.GAME_MOVE, JSONObject().put("at", 4), 2_000), rec(maya, ChatAppKind.GAME_MOVE, JSONObject().put("at", 0), 2_500), leave))
        val row = rows(listOf(g)).filterIsInstance<ChatRow.GameLeft>().single()
        assertEquals("Maya left the game", leaveText(row.leave, me, names))
        assertEquals("Maya left the game", g.game()!!.status(me, names))
        // A leave the game didn't accept (a stranger, once both sides are taken) shows nothing.
        val stranger = game("h", GameType.TTT, 1_000, listOf(rec(me, ChatAppKind.GAME_MOVE, JSONObject().put("at", 4), 2_000), rec(maya, ChatAppKind.GAME_MOVE, JSONObject().put("at", 0), 2_500), rec(sam, ChatAppKind.GAME_MOVE, GameRecords.leave(GameType.TTT), 3_000)))
        assertEquals(0, rows(listOf(stranger)).filterIsInstance<ChatRow.GameLeft>().size)
    }

    @Test
    fun seenOnlyUnderTheNewestSeenMessage() {
        val items = listOf(
            text("a", me, 1, "one", ChatTick.Seen),
            text("b", maya, 2, "reply"),
            text("c", me, 3, "two", ChatTick.Seen),
            text("d", maya, 4, "reply"),
            text("e", me, 5, "three", ChatTick.Delivered),
        )
        assertEquals("c", lastSeenMine(items))
        assertNull(lastSeenMine(items.filter { it.tick != ChatTick.Seen }))
    }
}
