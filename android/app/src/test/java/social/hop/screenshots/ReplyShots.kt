package social.hop.screenshots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.navigation.compose.rememberNavController
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.roborazziSystemPropertyOutputDirectory
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.Countdowns
import social.hop.data.ExpenseData
import social.hop.data.GameCard
import social.hop.data.GameType
import social.hop.data.MemoryPrefs
import social.hop.data.MoneyKind
import social.hop.data.NudgeKind
import social.hop.data.SharedLists
import social.hop.data.Split
import social.hop.data.SplitType
import social.hop.data.Splits
import social.hop.data.fake.FakeBackend
import social.hop.data.model.ChatAppKind
import social.hop.data.model.ChatSend
import social.hop.ui.LocalNavigator
import social.hop.ui.Navigator
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.messages.ChatScreen
import social.hop.ui.messages.LocalInlineFullScreen
import social.hop.ui.theme.HopTheme

/**
 * Replies to things that aren't text: a chess game, a poll, a file, a view-once photo, a nudge, a
 * list, a countdown and a bill split, each quoted in one line with its icon; then the reply strip
 * over the composer after a swipe on a nudge. Light and dark.
 * Run: `./gradlew :app:recordRoborazziDebug --tests 'social.hop.screenshots.ReplyShots'`.
 */
class ReplyShots : ScreenshotTest() {
    @get:Rule val rule = createComposeRule()

    private val now = 1_765_400_000_000L
    private var t = now

    /** A private chat with Maya: her cards up top, my replies to each at the bottom ([poke]: then a poke from her). */
    private fun chat(poke: Boolean): Pair<AppContainer, String> {
        val b = FakeBackend({ t++ }, startOnboarded = true)
        val c = AppContainer(null, b, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { t })
        val maya = b.feedOf("maya")
        runBlocking {
            val me = b.me().feed
            val chess = b.simulateChatCard(maya, maya, ChatAppKind.GAME, GameType.CHESS.fallback("Maya"), GameCard(GameType.CHESS, creatorWhite = false).encode())
            val poll = b.chatSend(maya, ChatSend("", sharedPostId = b.postPoll("Where to eat?", listOf("Dosa place", "Thai"), 86_400).id)).id
            val file = b.simulateChatCard(
                maya, maya, MoneyKind.FILE_OFFER, "📄 report.pdf\nUpdate Hop to get it",
                JSONObject().put("v", 1).put("id", "ab".repeat(32)).put("n", "report.pdf").put("s", 2_411_725).put("m", "application/pdf").toString(),
            )
            val once = b.simulateViewOnce(maya, maya, ByteArray(256) { it.toByte() }, JSONObject().put("t", "photo").toString())
            val list = b.simulateChatCard(maya, maya, ChatAppKind.LIST, "📝 Groceries\nUpdate Hop to see the list", SharedLists.card("Groceries", listOf("i0" to "Milk", "i1" to "Eggs")))
            val countdown = b.simulateChatCard(maya, maya, ChatAppKind.COUNTDOWN, "✈️ Goa trip\nUpdate Hop to see the countdown", Countdowns.card("Goa trip", "✈️", now + 9 * 86_400_000L))
            val split = b.simulateChatCard(
                maya, maya, MoneyKind.EXPENSE, "🧾 Dinner · ₹1,200\nUpdate Hop to see the split",
                Splits.encode(ExpenseData(120_000, "INR", "Dinner", maya, 0, Split(SplitType.EQUAL, mapOf(maya to 1L, me to 1L)))),
            )
            b.simulateNudgeFrom(maya, ChatAppKind.NUDGE_KIND, NudgeKind.WAVE.encode())
            val nudge = b.chatMessages(maya, 100).last { it.nudge }.id
            listOf(
                chess to "e4, obviously",
                poll to "Dosa, always",
                file to "Got it, reading tonight",
                once to "Ha, where was this?",
                nudge to "I'm up, I'm up",
                list to "Adding bread",
                countdown to "Nine days!",
                split to "Paying you now",
            ).forEach { (id, text) ->
                t += 60_000
                b.chatSend(maya, ChatSend(text, replyTo = id))
            }
            t += 60_000
            if (poke) b.simulateNudgeFrom(maya, ChatAppKind.NUDGE_KIND, NudgeKind.POKE.encode())
        }
        return c to maya
    }

    private fun render(name: String, dark: Boolean, strip: Boolean = false) {
        val (c, maya) = chat(poke = strip)
        rule.setContent {
            HopTheme(darkTheme = dark, reducedMotion = true) {
                CompositionLocalProvider(LocalAppContainer provides c, LocalInlineFullScreen provides true) {
                    val controller = rememberNavController()
                    val nav = remember(controller) { Navigator(controller) }
                    val px = with(LocalDensity.current) { { n: Int -> n.toDp() } }
                    CompositionLocalProvider(LocalNavigator provides nav) {
                        Box(Modifier.size(px(Phone.WIDTH_PX), px(Phone.HEIGHT_PX)).background(HopTheme.colors.background)) { ChatScreen(maya) }
                    }
                }
            }
        }
        settle()
        if (strip) {
            rule.onAllNodes(hasTestTag("nudge-sticker"), useUnmergedTree = true).onLast()
                .performTouchInput { swipe(center, center + Offset(420f, 0f), 400) }
            settle()
        }
        rule.onRoot().captureRoboImage("${roborazziSystemPropertyOutputDirectory()}/$name.png")
    }

    private fun settle() {
        repeat(12) {
            Thread.sleep(120)
            rule.mainClock.advanceTimeBy(150)
            rule.waitForIdle()
        }
    }

    @Test fun quotesLight() = render("reply-quotes-light", dark = false)
    @Test fun quotesDark() = render("reply-quotes-dark", dark = true)
    @Test fun stripLight() = render("reply-strip-light", dark = false, strip = true)
    @Test fun stripDark() = render("reply-strip-dark", dark = true, strip = true)
}
