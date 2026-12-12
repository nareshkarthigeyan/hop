package social.hop.screenshots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.roborazziSystemPropertyOutputDirectory
import org.junit.Rule
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.HopBackend
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.data.feed.Draft
import social.hop.data.model.FeedId
import social.hop.data.model.KarmaTier
import social.hop.ui.LocalNavigator
import social.hop.ui.Navigator
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.theme.HopTheme

/**
 * karma: longer posts at higher tiers. The composer at a Gold account's limit, with the line
 * that says what earns more room, and a long post folded in the feed behind "Show more".
 * Run: `./gradlew :app:recordRoborazziDebug --tests 'social.hop.screenshots.KarmaPostShots'`.
 */
class KarmaPostShots : ScreenshotTest() {
    @get:Rule val rule = createComposeRule()

    private val now = 1_765_400_000_000L

    /** Demo karma comes from demo activity, so a tier is put on for the shot. */
    private class AtTier(private val b: FakeBackend, private val tier: KarmaTier) : HopBackend by b {
        override suspend fun myPostLimit(): Int = tier.postLimit
        override suspend fun karma(feed: FeedId) = b.karma(feed).copy(tier = tier)
    }

    /** Exactly [chars] characters once trimmed, so a shot of "at the limit" really is at it. */
    private fun words(chars: Int): String {
        val sentence = "Hop keeps every feed on the phones that follow it, so a longer post costs the network nothing but the bytes it carries. "
        val text = buildString { while (length < chars) append(sentence) }.take(chars).trimEnd()
        return text + "…".repeat(chars - text.length)
    }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun render(name: String, dark: Boolean, backend: HopBackend, setUp: (AppContainer) -> Unit = {}, content: @Composable () -> Unit) {
        val container = AppContainer(null, backend, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
        setUp(container)
        rule.setContent {
            HopTheme(darkTheme = dark, reducedMotion = true) {
                CompositionLocalProvider(LocalAppContainer provides container) {
                    val controller = rememberNavController()
                    val nav = remember(controller) { Navigator(controller) }
                    CompositionLocalProvider(LocalNavigator provides nav) {
                        val px = with(LocalDensity.current) { { n: Int -> n.toDp() } }
                        Box(Modifier.size(px(Phone.WIDTH_PX), px(Phone.HEIGHT_PX)).background(HopTheme.colors.background)) { content() }
                    }
                }
            }
        }
        repeat(16) {
            Thread.sleep(150)
            rule.mainClock.advanceTimeBy(150)
            rule.waitForIdle()
        }
        rule.onRoot().captureRoboImage("${roborazziSystemPropertyOutputDirectory()}/$name.png")
    }

    /** The composer with a Gold account's 1,000 characters used up. */
    private fun composerAtLimit(dark: Boolean) {
        val backend = AtTier(FakeBackend({ now }, startOnboarded = true), KarmaTier.Gold)
        render(
            "karma-composer-gold-${if (dark) "dark" else "light"}",
            dark,
            backend,
            setUp = { c -> c.feedLocal.saveDraft(Draft(id = "shot", text = words(KarmaTier.Gold.postLimit), updatedAt = now)) },
        ) {
            social.hop.ui.compose.ComposeScreen(replyTo = null, quote = null, draft = "shot")
        }
    }

    @Test fun composerGoldLight() = composerAtLimit(dark = false)

    @Test fun composerGoldDark() = composerAtLimit(dark = true)

    /** A 2,000-character post in the feed: folded, with "Show more" under it. */
    private fun foldedPost(dark: Boolean) {
        val fake = FakeBackend({ now }, startOnboarded = true)
        fake.simulateIncomingPost("maya", words(KarmaTier.Diamond.postLimit))
        render("karma-folded-post-${if (dark) "dark" else "light"}", dark, fake) { social.hop.ui.home.HomeScreen() }
    }

    @Test fun foldedPostLight() = foldedPost(dark = false)

    @Test fun foldedPostDark() = foldedPost(dark = true)
}
