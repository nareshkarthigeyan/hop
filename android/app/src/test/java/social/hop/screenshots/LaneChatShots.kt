package social.hop.screenshots

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.Countdowns
import social.hop.data.GameCard
import social.hop.data.GameType
import social.hop.data.HopWords
import social.hop.data.MemoryPrefs
import social.hop.data.NudgeKind
import social.hop.data.SharedLists
import social.hop.data.Stroke
import social.hop.data.fake.FakeBackend
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatAppKind
import social.hop.data.model.ChatItem
import social.hop.data.model.Profile
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.Celebrate
import social.hop.ui.components.CheeringFriends
import social.hop.ui.components.Moment
import social.hop.ui.components.PlayfulButton
import social.hop.ui.components.PlayfulTone
import social.hop.ui.components.PopCheck
import social.hop.ui.components.StreakFlame
import social.hop.ui.messages.CanvasCard
import social.hop.ui.messages.CountdownCard
import social.hop.ui.messages.DoodleEditor
import social.hop.ui.messages.GameCardView
import social.hop.ui.messages.GameScreen
import social.hop.ui.messages.ListCard
import social.hop.ui.messages.LocalInlineFullScreen
import social.hop.ui.messages.NudgeSticker
import social.hop.ui.messages.countdown
import social.hop.ui.messages.game
import social.hop.ui.messages.sharedList
import java.time.LocalDate
import java.time.ZoneId

/** chat lane: the fun corners (games, lists, countdowns, nudges, doodles, the playful kit), light and dark. */
class LaneChatShots : ScreenshotTest() {
    private val now = System.currentTimeMillis()
    private val me = "@me.ed25519"
    private val maya = "@maya.ed25519"
    private val chat = maya
    private val names = mapOf(me to "you", maya to "Maya")

    private fun profile(feed: String, name: String, isMe: Boolean) = Profile(
        feed, name.lowercase() + ".k4a3", name, name, null, ByteArray(32) { (it * 7 + name.length).toByte() }, if (isMe) 0 else 1,
        3, 3, 4, isMe = isMe, iFollow = true, followsMe = true, blocked = false,
    )

    private var seq = 0L
    private fun rec(author: String, kind: Int, data: String) = ChatApp(author, author == me, now - 60_000 + seq, ++seq, kind, data)

    private fun card(creator: String, kind: Int, data: String, records: List<ChatApp>, text: String = "") = ChatItem(
        id = "card-$kind-${seq++}", author = profile(creator, if (creator == me) "You" else "Maya", creator == me), fromMe = creator == me,
        ts = now - 120_000, text = text, appCard = kind, apps = listOf(rec(creator, kind, data)) + records,
    )

    @Composable
    private fun Lane(content: @Composable () -> Unit) {
        val backend = FakeBackend({ now }, startOnboarded = true)
        val container = AppContainer(null, backend, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
        CompositionLocalProvider(LocalAppContainer provides container, LocalInlineFullScreen provides true) { content() }
    }

    private fun grid(type: GameType, moves: List<Pair<String, Int>>): ChatItem =
        card(me, ChatAppKind.GAME, GameCard(type).encode(), moves.map { (who, at) -> rec(who, ChatAppKind.GAME_MOVE, JSONObject().put("at", at).toString()) })

    private fun chess(sans: List<String>, creatorWhite: Boolean): ChatItem {
        val white = if (creatorWhite) maya else me
        val black = if (creatorWhite) me else maya
        val moves = sans.mapIndexed { i, m -> rec(if (i % 2 == 0) white else black, ChatAppKind.GAME_MOVE, JSONObject().put("m", m).put("ply", i).toString()) }
        return card(maya, ChatAppKind.GAME, GameCard(GameType.CHESS, creatorWhite = creatorWhite).encode(), moves)
    }

    @Test fun ticTacToeYourMove() = shots("104-tictactoe") {
        Lane { val i = grid(GameType.TTT, listOf(me to 4, maya to 0, me to 8, maya to 2)); GameScreen(chat, i, listOf(i), me, names) {} }
    }

    @Test fun ticTacToeWaiting() = shots("104-tictactoe-waiting") {
        Lane { val i = grid(GameType.TTT, listOf(me to 4)); GameScreen("group-1", i, listOf(i), me, names) {} }
    }

    @Test fun connectFour() = shots("104-connect-four") {
        Lane { val i = grid(GameType.C4, listOf(me to 3, maya to 3, me to 2, maya to 4, me to 4, maya to 1)); GameScreen(chat, i, listOf(i), me, names) {} }
    }

    @Test fun hopWords() = shots("104-hop-words") {
        Lane {
            val day = LocalDate.now(ZoneId.systemDefault())
            val answer = HopWords.wordFor(day, 1)!!
            val others = HopWords.ANSWERS_V1.filter { it != answer }
            val mine = listOf(others[3], others[40]).map { rec(me, ChatAppKind.GAME_MOVE, JSONObject().put("w", it).toString()) }
            val hers = listOf(others[7], others[11], answer).map { rec(maya, ChatAppKind.GAME_MOVE, JSONObject().put("w", it).toString()) }
            val i = card(me, ChatAppKind.GAME, GameCard(GameType.WORDS, day = day.toEpochDay()).encode(), mine + hers)
            GameScreen(chat, i, listOf(i), me, names) {}
        }
    }

    @Test fun trivia() = shots("104-trivia") {
        Lane { val i = card(me, ChatAppKind.GAME, GameCard(GameType.TRIVIA, seed = 42).encode(), emptyList()); GameScreen(chat, i, listOf(i), me, names) {} }
    }

    @Test fun chessMyMove() = shots("104-chess") {
        Lane { val i = chess(listOf("e2e4", "d7d5", "e4d5", "d8d5", "b1c3"), creatorWhite = false); GameScreen(chat, i, listOf(i), me, names) {} }
    }

    @Test fun chessCheckmate() = shots("104-chess-mate") {
        Lane { val i = chess(listOf("e2e4", "e7e5", "f1c4", "b8c6", "d1h5", "g8f6", "h5f7"), creatorWhite = false); GameScreen(chat, i, listOf(i), maya, names) {} }
    }

    @Test fun gameCards() = shots("104-cards", Frame.Component) {
        Lane {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val t = grid(GameType.TTT, listOf(me to 4, maya to 0))
                GameCardView(t, t.game()!!, me, names, chat) {}
                val c = chess(listOf("e2e4", "e7e5", "g1f3"), creatorWhite = false)
                GameCardView(c, c.game()!!, me, names, chat) {}
            }
        }
    }

    @Test fun youWon() = shots("104-you-won") {
        Lane { Celebrate(Moment.Win, onDone = {}) }
    }

    @Test fun ggRematch() = shots("104-gg-rematch") {
        Lane { Celebrate(Moment.Loss, onDone = {}, action = "Rematch" to {}) }
    }

    @Test fun listAndCountdown() = shots("103-list-countdown", Frame.Component) {
        Lane {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val ids = listOf("a", "b", "c", "d")
                val l = card(maya, ChatAppKind.LIST, SharedLists.card("Weekend trip", ids.zip(listOf("Tent", "Snacks", "Bug spray", "Map"))), listOf(rec(me, ChatAppKind.LIST_OP, SharedLists.tick("a", true)), rec(maya, ChatAppKind.LIST_OP, SharedLists.tick("c", true))))
                ListCard(chat, l, l.sharedList()!!, names) {}
                val cd = card(me, ChatAppKind.COUNTDOWN, Countdowns.card("Goa trip", "🏖️", now + 12L * 24 * 3_600_000), emptyList())
                CountdownCard(chat, cd, cd.countdown(emptySet())!!, me, emptySet())
            }
        }
    }

    @Test fun nudgeWar() = shots("99-nudge-war", Frame.Component) {
        Lane {
            val n = ChatItem(
                id = "n1", author = profile(maya, "Maya", false), fromMe = false, ts = now, text = null, nudge = true,
                apps = listOf(rec(maya, ChatAppKind.NUDGE_KIND, NudgeKind.HIGH_FIVE.encode())),
            )
            NudgeSticker(n, "Maya", war = 6, combo = true, lifted = false) {}
        }
    }

    @Test fun liveCanvas() = shots("109-live-canvas", Frame.Component) {
        Lane {
            fun wave(y: Float, color: Long, who: String) = Stroke((0..40).map { k -> k / 40f * 0.8f + 0.1f to y + 0.05f * kotlin.math.sin(k / 4f) }, color, 0.014f, author = who)
            CanvasCard(listOf(wave(0.3f, 0xFFE8453C, me), wave(0.5f, 0xFF2F7DF6, maya), wave(0.7f, 0xFF3FA34D, me))) {}
        }
    }

    @Test fun doodleEditor() = shots("109-doodle") {
        Lane { DoodleEditor(null, onSend = {}, onDismiss = {}) }
    }

    @Test fun playfulKit() = shots("playful-kit", Frame.Component) {
        Lane {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PlayfulButton("Play", {}, leading = "🎮")
                    PlayfulButton("Later", {}, tone = PlayfulTone.Soft)
                    PlayfulButton("Resign", {}, tone = PlayfulTone.Danger, small = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    PopCheck(true, size = 28.dp)
                    PopCheck(false, size = 28.dp)
                    StreakFlame(7)
                }
                CheeringFriends(cheering = true, size = 120.dp, modifier = Modifier.padding(4.dp).width(120.dp))
            }
        }
    }
}
