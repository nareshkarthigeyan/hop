package social.hop.screenshots

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.navigation.compose.rememberNavController
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.github.takahirom.roborazzi.roborazziSystemPropertyOutputDirectory
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.robolectric.annotation.Config
import social.hop.AppContainer
import social.hop.call.OngoingGroupCall
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.ui.Navigator
import social.hop.ui.LocalNavigator
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.hopViewModel
import social.hop.ui.discover.DiscoverScreen
import social.hop.ui.discover.DiscoverViewModel
import social.hop.ui.groups.GroupInviteScreen
import social.hop.ui.groups.JoinGroupScreen
import social.hop.ui.theme.HopTheme

/**
 * profile (#97, #68): Discover "around you", the join screen, the invite link screen and the public switch, on the
 * demo network (real names, posts, photos, groups), light and dark. Run:
 * `./gradlew :app:recordRoborazziDebug --tests 'social.hop.screenshots.DiscoverShowcaseTest'`.
 */
class DiscoverShowcaseTest : ScreenshotTest() {
    @get:Rule val rule = createComposeRule()

    private val now = 1_765_190_000_000L

    private fun container(): Pair<AppContainer, FakeBackend> {
        val backend = FakeBackend({ now }, startOnboarded = true)
        return AppContainer(null, backend, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now }) to backend
    }

    /** A call running in the first demo group, with two of its members. */
    private fun liveCall(backend: FakeBackend): OngoingGroupCall = runBlocking {
        val g = backend.groups().first()
        val me = backend.me().feed
        OngoingGroupCall(g.id, "s1", video = true, participants = g.members.filter { it.feed != me }.take(3), seenAt = now, confirmed = true)
    }

    @Composable
    private fun App(container: AppContainer, dark: Boolean, content: @Composable () -> Unit) {
        HopTheme(darkTheme = dark, reducedMotion = true) {
            CompositionLocalProvider(LocalAppContainer provides container) {
                val controller = rememberNavController()
                val nav = remember(controller) { Navigator(controller) }
                CompositionLocalProvider(LocalNavigator provides nav) { content() }
            }
        }
    }

    private fun waitTag(tag: String, ms: Long = 20_000) =
        rule.waitUntil(ms) { rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun save(name: String, screen: Boolean = false) {
        rule.waitForIdle()
        val path = "${roborazziSystemPropertyOutputDirectory()}/$name.png"
        if (screen) captureScreenRoboImage(path) else rule.onRoot().captureRoboImage(path)
    }

    private fun list(): SemanticsNodeInteraction = rule.onNode(hasTestTag("discover-list"))

    private fun discover(dark: Boolean, sections: Boolean) {
        val (container, backend) = container()
        val call = liveCall(backend)
        rule.setContent {
            App(container, dark) {
                // The same model DiscoverScreen asks for, given a running call.
                hopViewModel(key = "discover-") { DiscoverViewModel(it, null, flowOf(listOf(call))) }
                DiscoverScreen()
            }
        }
        for (t in listOf("discover-list", "live-call")) {
            runCatching { waitTag(t, 8_000) }.onFailure { save("debug-missing-$t-${if (dark) "dark" else "light"}"); println("MISSING $t") }
        }
        val sfx = if (dark) "dark" else "light"
        save("97-discover-top-$sfx")
        if (!sections) return
        for (key in listOf("popular-title", "people-header", "photos-title", "groups-title", "links-title", "graph-title")) {
            runCatching { list().performScrollToKey(key) }.onSuccess {
                rule.mainClock.advanceTimeBy(1_500)
                save("97-discover-${key.removeSuffix("-title").removeSuffix("-header")}-$sfx")
            }
        }
    }

    @Test fun discoverLight() = discover(dark = false, sections = true)

    @Test fun discoverDark() = discover(dark = true, sections = true)

    @Test
    @Config(qualifiers = "w360dp-h640dp-port-420dpi")
    fun discoverSmallPhone() = discover(dark = false, sections = false).also {
        java.io.File("${outDir()}/97-discover-top-light.png").renameTo(java.io.File("${outDir()}/97-discover-top-small.png"))
    }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun outDir() = roborazziSystemPropertyOutputDirectory()

    private fun joinScreen(dark: Boolean) {
        val (container, backend) = container()
        val code = runBlocking { backend.publicGroups(8).first { it.approval }.code }
        rule.setContent { App(container, dark) { JoinGroupScreen(code) } }
        waitTag("join-button")
        save("68-join-group-${if (dark) "dark" else "light"}")
    }

    @Test fun joinLight() = joinScreen(false)

    @Test fun joinDark() = joinScreen(true)

    private fun inviteScreen(dark: Boolean) {
        val (container, backend) = container()
        val gid = runBlocking {
            val me = backend.me().feed
            val g = backend.groups().firstOrNull { it.admin == me }?.id
                ?: backend.createGroup("Sunday ride", backend.friends(me).take(4).map { it.feed }).id
            backend.createGroupInviteLink(g, approval = true)
            g
        }
        rule.setContent { App(container, dark) { GroupInviteScreen(gid) } }
        waitTag("invite-qr")
        val sfx = if (dark) "dark" else "light"
        save("68-invite-link-$sfx")
        rule.onNode(hasTestTag("group-public"), useUnmergedTree = true).performScrollToNodeSafe()
        save("97-group-public-switch-$sfx")
        rule.onNode(hasTestTag("group-public"), useUnmergedTree = true).performClickSafe()
        rule.mainClock.advanceTimeBy(1_000)
        save("97-group-public-confirm-$sfx", screen = true)
    }

    private fun SemanticsNodeInteraction.performScrollToNodeSafe() = runCatching { performScrollTo() }

    private fun SemanticsNodeInteraction.performClickSafe() = runCatching { performClick() }

    @Test fun inviteLight() = inviteScreen(false)

    @Test fun inviteDark() = inviteScreen(true)
}
