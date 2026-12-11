package social.hop.screenshots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.roborazziSystemPropertyOutputDirectory
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.GameCard
import social.hop.data.GameType
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatAppKind
import social.hop.data.model.ChatItem
import social.hop.data.model.ChatTick
import social.hop.data.model.HopException
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.Navigator
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.messages.DuplicateGameNote
import social.hop.ui.messages.GameCardView
import social.hop.ui.messages.GameScreen
import social.hop.ui.messages.LocalInlineFullScreen
import social.hop.ui.messages.game
import social.hop.ui.theme.HopTheme

/**
 * fix091 (games): a move's delivery (sending, sent, delivered, delivered to 1 of 2), a move that
 * didn't send with Retry, the note on a game started twice, and the prompt on a quiet game. Each
 * on a 360 dp phone with the font at 130 %, light and dark.
 * Run: `./gradlew :app:recordRoborazziDebug --tests 'social.hop.screenshots.GamesReliableShots'`.
 */
class GamesReliableShots : ScreenshotTest() {
    @get:Rule val rule = createComposeRule()

    private val now = 1_765_400_000_000L
    private val day = 24L * 60 * 60 * 1000
    private val me = "@me.ed25519"
    private val maya = "@maya.ed25519"
    private val sam = "@sam.ed25519"
    private val group = "0123456789abcdef0123456789abcdef"
    private val names = mapOf(me to "you", maya to "Maya", sam to "Sam", group to "Maya")
    private var seq = 0L

    private fun container(): Pair<AppContainer, FakeBackend> {
        val backend = FakeBackend({ now }, startOnboarded = true)
        return AppContainer(null, backend, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now }) to backend
    }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun render(name: String, dark: Boolean, container: AppContainer = container().first, content: @Composable () -> Unit) {
        rule.setContent {
            HopTheme(darkTheme = dark, reducedMotion = true) {
                CompositionLocalProvider(LocalAppContainer provides container, LocalInlineFullScreen provides true) {
                    val controller = rememberNavController()
                    val nav = remember(controller) { Navigator(controller) }
                    val d = LocalDensity.current
                    CompositionLocalProvider(LocalNavigator provides nav, LocalDensity provides Density(d.density, fontScale = 1.3f)) {
                        Box(Modifier.size(360.dp, 640.dp).background(HopTheme.colors.background)) { content() }
                    }
                }
            }
        }
        repeat(12) {
            Thread.sleep(120)
            rule.mainClock.advanceTimeBy(150)
            rule.waitForIdle()
        }
        rule.onRoot().captureRoboImage("${roborazziSystemPropertyOutputDirectory()}/games2-$name-${if (dark) "dark" else "light"}.png")
    }

    private fun profile(feed: String, name: String) = Profile(
        feed, name.lowercase() + ".k4a3", name, name, null, ByteArray(32) { (it * 7 + name.length).toByte() }, if (feed == me) 0 else 1,
        3, 3, 4, isMe = feed == me, iFollow = true, followsMe = true, blocked = false,
    )

    private fun move(who: String, at: Int, ply: Int, ts: Long, tick: ChatTick? = null, to: List<String> = emptyList(), of: Int = 1) =
        ChatApp(who, who == me, ts, ++seq, ChatAppKind.GAME_MOVE, JSONObject().put("g", "ttt").put("at", at).put("ply", ply).toString(), if (who == me) tick else null, to, of)

    private fun ttt(id: String, ts: Long, creator: String, moves: List<ChatApp>) = ChatItem(
        id = id, author = profile(creator, if (creator == me) "You" else "Maya"), fromMe = creator == me, ts = ts, text = "",
        appCard = ChatAppKind.GAME, apps = listOf(ChatApp(creator, creator == me, ts, ++seq, ChatAppKind.GAME, GameCard(GameType.TTT).encode())) + moves,
    )

    /** Me, then Maya, then my move in the state given. */
    private fun myMove(tick: ChatTick, to: List<String> = emptyList()) =
        ttt("g1", now - 60_000, me, listOf(move(me, 4, 0, now - 50_000, ChatTick.Seen, listOf(maya)), move(maya, 0, 1, now - 40_000), move(me, 8, 2, now - 5_000, tick, to)))

    private fun screen(name: String, dark: Boolean, chat: String = maya, container: AppContainer = container().first, item: () -> ChatItem) =
        render(name, dark, container) { val i = remember { item() }; GameScreen(chat, i, listOf(i), me, names) {} }

    @Test fun sendingLight() = screen("sending", false) { myMove(ChatTick.Pending) }
    @Test fun sentLight() = screen("sent", false) { myMove(ChatTick.Sent) }
    @Test fun sentDark() = screen("sent", true) { myMove(ChatTick.Sent) }
    @Test fun deliveredLight() = screen("delivered", false) { myMove(ChatTick.Delivered, listOf(maya)) }
    @Test fun deliveredDark() = screen("delivered", true) { myMove(ChatTick.Delivered, listOf(maya)) }
    @Test fun seenLight() = screen("seen", false) { myMove(ChatTick.Seen, listOf(maya)) }

    /** A group: Maya has it, Sam doesn't yet. */
    private fun groupMove() = ttt(
        "g2", now - 60_000, me,
        listOf(move(me, 4, 0, now - 50_000, ChatTick.Seen, listOf(maya, sam), 2), move(maya, 0, 1, now - 40_000), move(me, 8, 2, now - 5_000, ChatTick.Sent, listOf(sam), 2)),
    )

    @Test fun groupLight() = screen("group-1-of-2", false, chat = group) { groupMove() }
    @Test fun groupDark() = screen("group-1-of-2", true, chat = group) { groupMove() }

    /** A move the core refused: it isn't on the board, and Retry is offered. */
    private fun failed(dark: Boolean) {
        val (c, b) = container()
        val chat = b.feedOf("maya")
        val card = kotlinx.coroutines.runBlocking { b.chatCardSend(chat, ChatAppKind.GAME, GameType.TTT.fallback("You"), GameCard(GameType.TTT).encode()) }
        b.chatAppFailure = HopException.Invalid("Still restoring your feed")
        c.gameOutbox.send(chat, card.id, JSONObject().put("g", "ttt").put("at", 4).put("ply", 0))
        repeat(50) { if (c.gameOutbox.entries.value.none { it.failed }) Thread.sleep(20) }
        val item = kotlinx.coroutines.runBlocking { b.chatMessages(chat, 50).first { it.id == card.id } }
        val myFeed = kotlinx.coroutines.runBlocking { b.me().feed }
        render("failed", dark, c) { GameScreen(chat, item, listOf(item), myFeed, mapOf(chat to "Maya")) {} }
    }

    @Test fun failedLight() = failed(false)
    @Test fun failedDark() = failed(true)

    /** Maya and I started tic-tac-toe at the same moment: mine continues, hers is a note. */
    private fun duplicate(dark: Boolean) = render("duplicate", dark) {
        val mine = remember { ttt("a", now - 60_000, me, listOf(move(me, 4, 0, now - 55_000, ChatTick.Delivered, listOf(maya)))) }
        Column(Modifier.padding(12.dp)) {
            GameCardView(mine, mine.game()!!, me, names, maya) {}
            DuplicateGameNote(GameType.TTT) {}
        }
    }

    @Test fun duplicateLight() = duplicate(false)
    @Test fun duplicateDark() = duplicate(true)

    /** A game nobody has touched for 4 days. */
    private fun stale(dark: Boolean) = screen("stale", dark) {
        ttt("g3", now - 5 * day, me, listOf(move(me, 4, 0, now - 5 * day + 60_000, ChatTick.Seen, listOf(maya)), move(maya, 0, 1, now - 4 * day)))
    }

    @Test fun staleLight() = stale(false)
    @Test fun staleDark() = stale(true)
}
