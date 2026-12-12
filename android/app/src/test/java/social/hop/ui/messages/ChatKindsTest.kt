package social.hop.ui.messages

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import social.hop.data.Countdowns
import social.hop.data.ExpenseData
import social.hop.data.GameCard
import social.hop.data.GameType
import social.hop.data.LiveCanvas
import social.hop.data.MoneyKind
import social.hop.data.NudgeKind
import social.hop.data.SharedLists
import social.hop.data.Split
import social.hop.data.SplitType
import social.hop.data.Splits
import social.hop.data.ViewOnce
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatAppKind
import social.hop.data.model.ChatItem
import social.hop.data.model.ChatMedia
import social.hop.data.model.ChatMediaKind
import social.hop.data.model.ChatReply
import social.hop.data.model.JamInvite
import social.hop.data.model.Profile
import social.hop.data.model.SharedPost
import social.hop.jam.PlaylistCards
import social.hop.ui.TestData
import java.lang.reflect.Modifier

/** Replies: every kind of chat item has a one-line quote, and a swipe on any row knows what it quotes. */
class ChatKindsTest {
    private val me = TestData.person("me", "Me", hop = 0)
    private val maya = TestData.person("maya", "Maya")
    private val ctx = ChatKindContext(me.feed, mapOf(me.feed to "you", maya.feed to "Maya"), dm = maya.feed, peerName = "Maya")
    private var seq = 0L

    private fun rec(author: Profile, kind: Int, data: String, ts: Long = 1_000) = ChatApp(author.feed, author.isMe, ts, ++seq, kind, data)
    private fun item(author: Profile = maya, text: String? = "", id: String = "m${++seq}") = ChatItem(id, author, author.isMe, 1_000, text)
    private fun card(kind: Int, data: String, author: Profile = maya, extra: List<ChatApp> = emptyList()) =
        item(author, "${author.name} did something\nUpdate Hop to see it").copy(appCard = kind, apps = listOf(rec(author, kind, data)) + extra)
    private fun media(kind: Int, mime: String = "image/jpeg", ms: Long = 0) = ChatMedia("h${++seq}", kind, mime, 10, 10, ms, 100, ByteArray(0), true)
    private fun post(text: String) = SharedPost("p1", maya, text, 1_000, 0, inNetwork = true, held = true)

    private val hash = "ab".repeat(32)

    /** One card of every kind the app draws, keyed by its kind number. */
    private val cards: Map<Int, ChatItem> by lazy {
        mapOf(
            ChatAppKind.LIST to card(ChatAppKind.LIST, SharedLists.card("Groceries", listOf("i0" to "Milk", "i1" to "Eggs"))),
            ChatAppKind.COUNTDOWN to card(ChatAppKind.COUNTDOWN, Countdowns.card("Goa trip", "✈️", 9_000_000_000_000)),
            // My chess game, me white: my move.
            ChatAppKind.GAME to card(ChatAppKind.GAME, GameCard(GameType.CHESS, creatorWhite = true).encode(), author = me),
            ChatAppKind.CANVAS to card(ChatAppKind.CANVAS, LiveCanvas.card()),
            ViewOnce.KIND to card(ViewOnce.KIND, JSONObject().put("k", "").put("h", hash).put("n", 5000).put("d", JSONObject().put("t", "photo")).toString()),
            PlaylistCards.KIND to card(PlaylistCards.KIND, JSONObject().put("v", 1).put("t", "Road trip").put("n", 1).put("s", JSONArray().put(JSONArray().put("dQw4w9WgXcQ").put("A").put("B").put(200))).toString()),
            MoneyKind.EXPENSE to card(MoneyKind.EXPENSE, Splits.encode(ExpenseData(120_000, "INR", "Dinner", maya.feed, 0, Split(SplitType.EQUAL, mapOf(maya.feed to 1L, me.feed to 1L))))),
            MoneyKind.PAYMENT to card(MoneyKind.PAYMENT, Splits.payment(me.feed, maya.feed, 50_000, "INR")),
            MoneyKind.FILE_OFFER to card(MoneyKind.FILE_OFFER, JSONObject().put("v", 1).put("id", hash).put("n", "report.pdf").put("s", 2_411_725).put("m", "application/pdf").toString()),
        )
    }

    /** Card kinds that exist on the wire but that this version doesn't draw yet (they show their text). */
    private val notDrawnYet = setOf(MoneyKind.CHECK_IN, MoneyKind.STEP_CHALLENGE)

    private fun quote(i: ChatItem) = i.kind(ctx).replyPreview().line

    @Test
    fun everyKindReadsAsOneLine() {
        val nudge = item(maya, null).copy(nudge = true, apps = listOf(rec(maya, ChatAppKind.NUDGE_KIND, NudgeKind.WAVE.encode())))
        val myNudge = item(me, null).copy(nudge = true)
        val cases = listOf(
            item(text = "See you at 8") to "See you at 8",
            item(text = null).copy(removed = true) to "Message removed",
            item(text = null).copy(media = listOf(media(ChatMediaKind.IMAGE))) to "📷 Photo",
            item(text = null).copy(media = List(3) { media(ChatMediaKind.IMAGE) }) to "📷 3 photos",
            item(text = null).copy(media = listOf(media(ChatMediaKind.IMAGE, "image/gif"))) to "📷 GIF",
            item(text = "Sunset!").copy(media = listOf(media(ChatMediaKind.IMAGE))) to "📷 Sunset!",
            item(text = null).copy(media = listOf(media(ChatMediaKind.VOICE, "audio/mp4", 12_400))) to "🎤 Voice message · 0:12",
            item(text = null).copy(media = listOf(media(7))) to "📎 Attachment",
            item(text = "").copy(sharedPost = post("Pier at dawn\nmore")) to "📝 Post by Maya · Pier at dawn",
            item(text = "").copy(sharedPost = post("Where to eat?\n\n1. Tacos\n2. Ramen\n\nPoll: vote in Hop 0.4 or later")) to "📊 Poll · Where to eat?",
            item(text = null).copy(jam = JamInvite("c", "r", "Friday mix", maya, ended = false, joined = false)) to "🎧 Jam · Friday mix",
            item(text = null).copy(event = "Maya added Kenji") to "Maya added Kenji",
            nudge to "👋 Maya waved at you",
            myNudge to "👉 You poked Maya",
            cards.getValue(ChatAppKind.GAME) to "♟️ Chess · Your move",
            cards.getValue(ChatAppKind.LIST) to "📋 List · Groceries · 0 of 2 done",
            cards.getValue(ChatAppKind.COUNTDOWN) to "✈️ Countdown · Goa trip",
            cards.getValue(ChatAppKind.CANVAS) to "🎨 Live canvas",
            cards.getValue(ViewOnce.KIND) to "① View-once photo",
            cards.getValue(PlaylistCards.KIND) to "🎵 Playlist · Road trip",
            cards.getValue(MoneyKind.EXPENSE) to "🧾 Expense · Dinner · ₹1,200",
            cards.getValue(MoneyKind.PAYMENT) to "💸 Payment · ₹500",
            cards.getValue(MoneyKind.FILE_OFFER) to "📄 report.pdf · 2.3 MB",
            card(MoneyKind.CHECK_IN, "{}") to "Maya did something",
        )
        for ((i, line) in cases) assertEquals(line, quote(i))
        // The table covers every kind there is.
        val covered = cases.map { it.first.kind(ctx)::class.java }.toSet()
        val all = ChatKind::class.java.declaredClasses.filter { ChatKind::class.java.isAssignableFrom(it) }.toSet()
        assertEquals(all - covered, emptySet<Class<*>>())
    }

    @Test
    fun everyCardKindTheAppDrawsHasItsOwnQuote() {
        // Every card kind number declared in the app (30-39 and 60-69).
        val declared = listOf(ChatAppKind::class.java, MoneyKind::class.java, ViewOnce::class.java, PlaylistCards::class.java)
            .flatMap { holder ->
                holder.declaredFields
                    .filter { Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType && !it.name.endsWith("MAX") }
                    .map { it.isAccessible = true; it.getInt(null) }
            }
            .filter { it in 30..39 || it in 60..69 }
            .toSet()
        assertEquals("a new card kind needs a fixture here and a ChatKind", declared - notDrawnYet, cards.keys)
        for ((kind, c) in cards) {
            val k = c.kind(ctx)
            assertFalse("card $kind reads as a card of its own, not its fallback text", k is ChatKind.OtherCard || k is ChatKind.Text)
        }
    }

    @Test
    fun aViewOnceQuoteNeverShowsThePhoto() {
        val withKey = cards.getValue(ViewOnce.KIND).let { c ->
            c.copy(apps = listOf(rec(maya, ViewOnce.KIND, JSONObject().put("k", "cd".repeat(32)).put("h", hash).put("n", 5000).put("d", JSONObject().put("t", "video")).toString())))
        }
        val line = quote(withKey)
        assertEquals("① View-once video", line)
        assertFalse(line.contains(hash) || line.contains("cd".repeat(4)))
        // Even when its record doesn't read, it is only ever "View-once photo".
        assertEquals("① View-once photo", quote(cards.getValue(ViewOnce.KIND).copy(apps = emptyList())))
    }

    @Test
    fun aReplyQuotesTheOriginalWhenItIsHereAndTheCoreSummaryOtherwise() {
        val game = cards.getValue(ChatAppKind.GAME)
        val r = ChatReply(game.id, me, "You started a game of chess", removed = false)
        assertEquals("♟️ Chess · Your move", r.preview(game, ctx).line)
        assertEquals("You started a game of chess", r.preview(null, ctx).line)
        assertEquals("Not on this phone", ChatReply("x", null, null, removed = false).preview(null, ctx).line)
        assertEquals("Message removed", r.copy(removed = true).preview(game, ctx).line)
    }

    @Test
    fun aSwipeOnAnyRowRepliesToWhatItShows() {
        val text = item(text = "hi")
        val nudge = item(maya, null).copy(nudge = true)
        val event = item(text = null).copy(event = "Maya joined")
        val game = cards.getValue(ChatAppKind.GAME)
        val byId = listOf(text, nudge, event, game).associateBy { it.id }
        assertSame(text, ChatRow.Message(text).replyTarget(byId))
        assertNull(ChatRow.Message(text, pending = true).replyTarget(byId))
        assertNull(ChatRow.Message(text.copy(removed = true)).replyTarget(byId))
        assertSame(nudge, ChatRow.System(nudge).replyTarget(byId))
        assertNull(ChatRow.System(event).replyTarget(byId))
        // A move's line quotes its game.
        val ping = GameNotice(game.id, GameType.CHESS, maya.feed, fromMe = false, to = me.feed, ts = 2_000, key = "k")
        assertSame(game, ChatRow.GamePings(game.id, GameType.CHESS, listOf(ping)).replyTarget(byId))
    }

    @Test
    fun onlyAPollPostReadsAsAPoll() {
        assertEquals("Where to eat?", ChatPolls.question("Where to eat?\n\n1. Tacos\n2. Ramen\n\nPoll: vote in Hop 0.4 or later"))
        assertNull(ChatPolls.question("Poll: vote in Hop 0.4 or later is what it said"))
        assertNull(ChatPolls.question("Just a post"))
    }
}
