package social.hop.screenshots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.roborazziSystemPropertyOutputDirectory
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.GameCard
import social.hop.data.GameRecords
import social.hop.data.GameType
import social.hop.data.HopWords
import social.hop.data.MemoryPrefs
import social.hop.data.NudgeKind
import social.hop.data.fake.FakeBackend
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatAppKind
import social.hop.data.model.ChatItem
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.Navigator
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.messages.GameScreen
import social.hop.ui.messages.LocalInlineFullScreen
import social.hop.ui.theme.HopTheme
import java.time.LocalDate
import java.time.ZoneId

/**
 * 0.9.1 fixes (#124): game pings folded, leaving a game, Hop Words full screen, every game on a
 * small phone with large text, the wave nudge, the invite row, Seen, Live now's empty state.
 * Run: `./gradlew :app:recordRoborazziDebug --tests 'social.hop.screenshots.Fix091Shots'`.
 */
class Fix091Shots : ScreenshotTest() {
    @get:Rule val rule = createComposeRule()

    private val now = 1_765_400_000_000L

    private fun container(): Pair<AppContainer, FakeBackend> {
        val backend = FakeBackend({ now }, startOnboarded = true)
        return AppContainer(null, backend, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now }) to backend
    }

    /** [small]: a 360 x 640 dp phone with the font size at 130 %. */
    @OptIn(ExperimentalRoborazziApi::class)
    private fun render(
        name: String,
        dark: Boolean = false,
        small: Boolean = false,
        container: AppContainer = container().first,
        then: () -> Unit = {},
        content: @Composable () -> Unit,
    ) {
        rule.setContent {
            HopTheme(darkTheme = dark, reducedMotion = true) {
                CompositionLocalProvider(LocalAppContainer provides container, LocalInlineFullScreen provides true) {
                    val controller = rememberNavController()
                    val nav = remember(controller) { Navigator(controller) }
                    val d = LocalDensity.current
                    val density = if (small) Density(d.density, fontScale = 1.3f) else d
                    CompositionLocalProvider(LocalNavigator provides nav, LocalDensity provides density) {
                        val px = with(d) { { n: Int -> n.toDp() } }
                        val size = if (small) Modifier.size(360.dp, 640.dp) else Modifier.size(px(Phone.WIDTH_PX), px(Phone.HEIGHT_PX))
                        Box(size.background(HopTheme.colors.background)) { content() }
                    }
                }
            }
        }
        settle()
        then()
        settle()
        rule.onRoot().captureRoboImage("${roborazziSystemPropertyOutputDirectory()}/f091-$name.png")
    }

    private fun settle() {
        repeat(12) {
            Thread.sleep(120)
            rule.mainClock.advanceTimeBy(150)
            rule.waitForIdle()
        }
    }

    // ---- Games, built from records like LaneChatShots ----------------------------------------

    private val me = "@me.ed25519"
    private val maya = "@maya.ed25519"
    private val names = mapOf(me to "you", maya to "Maya")
    private var seq = 0L
    private fun profile(feed: String, name: String) = Profile(
        feed, name.lowercase() + ".k4a3", name, name, null, ByteArray(32) { (it * 7 + name.length).toByte() }, if (feed == me) 0 else 1,
        3, 3, 4, isMe = feed == me, iFollow = true, followsMe = true, blocked = false,
    )
    private fun rec(author: String, kind: Int, data: String) = ChatApp(author, author == me, now - 60_000 + seq, ++seq, kind, data)
    private fun card(creator: String, data: String, records: List<ChatApp>) = ChatItem(
        id = "card-${seq++}", author = profile(creator, if (creator == me) "You" else "Maya"), fromMe = creator == me,
        ts = now - 120_000, text = "", appCard = ChatAppKind.GAME, apps = listOf(rec(creator, ChatAppKind.GAME, data)) + records,
    )
    private fun grid(type: GameType, moves: List<Pair<String, Int>>, extra: List<ChatApp> = emptyList()) =
        card(me, GameCard(type).encode(), moves.map { (who, at) -> rec(who, ChatAppKind.GAME_MOVE, JSONObject().put("at", at).toString()) } + extra)
    private fun chess(sans: List<String>) = card(
        maya, GameCard(GameType.CHESS, creatorWhite = false).encode(),
        sans.mapIndexed { i, m -> rec(if (i % 2 == 0) me else maya, ChatAppKind.GAME_MOVE, JSONObject().put("m", m).put("ply", i).toString()) },
    )
    private fun words(mine: Int): ChatItem {
        val day = LocalDate.now(ZoneId.systemDefault())
        val answer = HopWords.wordFor(day, 1)!!
        val others = HopWords.ANSWERS_V1.filter { it != answer }
        val my = others.take(mine).map { rec(me, ChatAppKind.GAME_MOVE, JSONObject().put("w", it).toString()) }
        val hers = listOf(others[7], others[11], answer).map { rec(maya, ChatAppKind.GAME_MOVE, JSONObject().put("w", it).toString()) }
        return card(me, GameCard(GameType.WORDS, day = day.toEpochDay()).encode(), my + hers)
    }
    private fun trivia() = card(me, GameCard(GameType.TRIVIA, seed = 42).encode(), emptyList())

    private fun game(name: String, dark: Boolean = false, small: Boolean = false, chat: String = maya, then: () -> Unit = {}, item: () -> ChatItem) =
        render(name, dark, small, then = then) { val i = remember { item() }; GameScreen(chat, i, listOf(i), me, names) {} }

    @Test fun wordsLight() = game("words-full-light") { words(2) }
    @Test fun wordsDark() = game("words-full-dark", dark = true) { words(2) }
    @Test fun wordsSmall() = game("words-small") { words(3) }
    @Test fun wordsDoneSmall() = game("words-done-small", small = true) { words(6) }
    @Test fun wordsPlayingSmall() = game("words-playing-small", small = true) { words(2) }
    @Test fun tttSmall() = game("ttt-small", small = true) { grid(GameType.TTT, listOf(me to 4, maya to 0, me to 8)) }
    @Test fun tttWaitingSmall() = game("ttt-waiting-small", small = true, chat = "0123456789abcdef0123456789abcdef") { grid(GameType.TTT, listOf(me to 4)) }
    @Test fun c4Small() = game("c4-small", small = true) { grid(GameType.C4, listOf(me to 3, maya to 3, me to 2, maya to 4)) }
    @Test fun c4Light() = game("c4-light") { grid(GameType.C4, listOf(me to 3, maya to 3, me to 2, maya to 4)) }
    @Test fun chessSmall() = game("chess-small", small = true) { chess(listOf("e2e4", "d7d5", "e4d5", "d8d5", "b1c3")) }
    @Test fun chessSmallDark() = game("chess-small-dark", dark = true, small = true) { chess(listOf("e2e4", "d7d5", "e4d5", "d8d5", "b1c3")) }
    @Test fun triviaSmall() = game("trivia-small", small = true) { trivia() }

    private fun openLeave() {
        rule.onNode(hasTestTag("game-more")).performClick()
        settle()
        rule.onAllNodes(hasText("Leave game").or(hasText("Resign"))).onLast().performClick()
    }

    @Test fun leaveConfirmLight() = game("leave-confirm-light", then = ::openLeave) { grid(GameType.TTT, listOf(me to 4, maya to 0)) }
    @Test fun leaveConfirmDark() = game("leave-confirm-dark", dark = true, then = ::openLeave) { grid(GameType.TTT, listOf(me to 4, maya to 0)) }
    @Test fun resignConfirm() = game("resign-confirm", small = true, then = ::openLeave) { chess(listOf("e2e4", "e7e5")) }
    @Test fun leftGame() = game("left-game") {
        grid(GameType.C4, listOf(me to 3, maya to 3), listOf(rec(maya, ChatAppKind.GAME_MOVE, GameRecords.leave(GameType.C4).toString())))
    }

    // ---- Chats on the demo network -----------------------------------------------------------

    /** A group chat where Maya pinged me four times about one chess game, and once about Connect Four. */
    private fun pingedGroup(dark: Boolean) {
        val (c, b) = container()
        val (group, myFeed) = runBlocking { b.groups().first { it.iAmMember }.id to b.me().feed }
        val mayaFeed = b.feedOf("maya")
        val chess = b.simulateChatCard(group, mayaFeed, ChatAppKind.GAME, GameType.CHESS.fallback("Maya"), GameCard(GameType.CHESS).encode())
        b.simulateChatApp(group, mayaFeed, chess, ChatAppKind.GAME_MOVE, JSONObject().put("m", "e2e4").put("ply", 0).toString())
        val c4 = b.simulateChatCard(group, mayaFeed, ChatAppKind.GAME, GameType.C4.fallback("Maya"), GameCard(GameType.C4).encode())
        repeat(4) { b.simulateChatApp(group, mayaFeed, chess, ChatAppKind.GAME_MOVE, GameRecords.ping(GameType.CHESS, myFeed).toString()) }
        b.simulateChatApp(group, mayaFeed, c4, ChatAppKind.GAME_MOVE, GameRecords.ping(GameType.C4, null).toString())
        render(if (dark) "pings-group-dark" else "pings-group-light", dark, container = c) { social.hop.ui.messages.GroupChatScreen(group) }
    }

    @Test fun pingsLight() = pingedGroup(false)
    @Test fun pingsDark() = pingedGroup(true)

    /** A private chat: a game Maya left, and my messages she has seen (Seen under the newest only). */
    @Test fun leftAndSeen() {
        val (c, b) = container()
        val mayaFeed = b.feedOf("maya")
        val myFeed = runBlocking { b.me().feed }
        val ttt = runBlocking { b.chatCardSend(mayaFeed, ChatAppKind.GAME, GameType.TTT.fallback("You"), GameCard(GameType.TTT).encode()).id }
        runBlocking { b.chatAppSend(mayaFeed, ttt, ChatAppKind.GAME_MOVE, JSONObject().put("at", 4).put("next", mayaFeed).toString()) }
        b.simulateChatApp(mayaFeed, mayaFeed, ttt, ChatAppKind.GAME_MOVE, JSONObject().put("at", 0).put("next", myFeed).toString())
        b.simulateChatApp(mayaFeed, mayaFeed, ttt, ChatAppKind.GAME_MOVE, GameRecords.leave(GameType.TTT).toString())
        render("left-and-seen", container = c) { social.hop.ui.messages.ChatScreen(mayaFeed) }
    }

    /** A wave from Maya, through the same path as a real one (the nudge, then its kind). */
    @Test fun waveNudge() {
        val (c, b) = container()
        val mayaFeed = b.feedOf("maya")
        runBlocking {
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
            val l = c.nudges.listen(scope, b.events)
            val got = kotlinx.coroutines.CompletableDeferred<social.hop.service.NudgeCenter.Incoming>()
            val loop = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                b.events.collect { e -> if (e is social.hop.data.model.HopEvent.Nudged) got.complete(c.nudges.received(e.fromFeed, e.ts, "Maya")) }
            }
            b.simulateNudgeFrom(mayaFeed, ChatAppKind.NUDGE_KIND, NudgeKind.WAVE.encode())
            c.nudges.popUp(kotlinx.coroutines.withTimeout(5_000) { got.await() })
            loop.cancel()
            l.cancel()
        }
        render("wave-nudge", container = c) { social.hop.ui.messages.NudgePopupHost() }
    }

    @Test fun inviteLink() {
        val (c, b) = container()
        val group = runBlocking {
            val g = b.createGroup("Book club", listOf(b.feedOf("maya"), b.feedOf("theo")))
            b.createGroupInviteLink(g.id, true, 0, 0)
            g.id
        }
        render("invite-row", container = c) { social.hop.ui.groups.GroupInviteScreen(group) }
    }

    // ---- Doodle posts --------------------------------------------------------------------------

    /** A sun over hills, drawn the way the canvas draws strokes. */
    private fun sunStrokes(): List<social.hop.data.Stroke> {
        fun circle(cx: Float, cy: Float, r: Float) = (0..36).map { k -> val a = k * Math.PI / 18; (cx + r * kotlin.math.cos(a)).toFloat() to (cy + r * kotlin.math.sin(a) * 0.75f).toFloat() }
        val hills = (0..40).map { k -> val x = k / 40f; x to (0.72f - 0.08f * kotlin.math.sin(x * 9.0).toFloat()) }
        val rays = (0 until 8).map { k ->
            val a = k * Math.PI / 4
            listOf((0.5f + 0.2f * kotlin.math.cos(a)).toFloat() to (0.35f + 0.15f * kotlin.math.sin(a)).toFloat(), (0.5f + 0.27f * kotlin.math.cos(a)).toFloat() to (0.35f + 0.2f * kotlin.math.sin(a)).toFloat())
        }
        return listOf(social.hop.data.Stroke(circle(0.5f, 0.35f, 0.14f), 0xFFF2B636, 0.03f)) +
            rays.map { social.hop.data.Stroke(it, 0xFFE8453C, 0.014f) } +
            social.hop.data.Stroke(hills, 0xFF2E7D3A, 0.03f)
    }

    private fun drawSun() {
        rule.onNode(hasTestTag("add-doodle")).performClick()
        settle()
        rule.onNode(hasTestTag("doodle-canvas")).performTouchInput {
            swipe(center.copy(x = width * 0.2f, y = height * 0.7f), center.copy(x = width * 0.8f, y = height * 0.65f), 300)
        }
        rule.onNode(hasTestTag("doodle-canvas")).performTouchInput {
            swipe(center.copy(x = width * 0.5f, y = height * 0.2f), center.copy(x = width * 0.5f, y = height * 0.45f), 300)
        }
        rule.onNode(hasTestTag("doodle-canvas")).performTouchInput {
            swipe(center.copy(x = width * 0.35f, y = height * 0.32f), center.copy(x = width * 0.65f, y = height * 0.32f), 300)
        }
    }

    @Test fun doodleButtonInComposer() = render("doodle-button") { social.hop.ui.compose.ComposeScreen(null, null) }

    @Test fun doodleEditorOpen() {
        render("doodle-editor", then = ::drawSun) { social.hop.ui.compose.ComposeScreen(null, null) }
    }

    @Test fun doodleInComposerLight() = doodleInComposer(false)
    @Test fun doodleInComposerDark() = doodleInComposer(true)

    private fun doodleInComposer(dark: Boolean) {
        render(if (dark) "doodle-composer-dark" else "doodle-composer-light", dark, then = {
            drawSun()
            settle()
            rule.onNode(hasTestTag("doodle-send")).performClick()
            settle()
            rule.onNode(hasTestTag("compose-field")).performTextInput("Sunday sketch")
        }) { social.hop.ui.compose.ComposeScreen(null, null) }
    }

    @Test fun doodlePostedLight() = doodlePosted(false)
    @Test fun doodlePostedDark() = doodlePosted(true)

    private fun doodlePosted(dark: Boolean) {
        val (c, b) = container()
        val post = runBlocking {
            val bmp = social.hop.ui.messages.renderDoodle(900, 1200, null, sunStrokes(), emptyList())
            b.postWithImages("Sunday sketch", null, null, listOf(social.hop.media.ImageCodec.postImage(bmp)))
        }
        render(if (dark) "doodle-posted-dark" else "doodle-posted-light", dark, container = c) { social.hop.ui.thread.ThreadScreen(post.id, null) }
    }
}
