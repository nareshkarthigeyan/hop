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

    /** The demo network with almost nothing around: no friends yet, two public groups. */
    private class Sparse(private val b: FakeBackend) : social.hop.data.HopBackend by b {
        override suspend fun suggestions(limit: Int) = emptyList<social.hop.data.model.Profile>()
        override suspend fun popularWithFriends(limit: Int, refresh: Boolean) = emptyList<social.hop.ui.discover.PopularPost>()
        override suspend fun friendsOnline() = emptyList<social.hop.data.model.Profile>()
        override suspend fun networkTimeline(limit: Int, beforeTs: Long?) = emptyList<social.hop.data.model.Post>()
        override suspend fun friendsTimeline(limit: Int, beforeTs: Long?) = emptyList<social.hop.data.model.Post>()
        override suspend fun friends(feed: String) = emptyList<social.hop.data.model.Profile>()
        override suspend fun friendsCount(feed: String): Int? = 0
        override fun liveJams() = flowOf(emptyList<social.hop.data.model.LiveJam>())
    }

    /** Downloads the demo's photos first, the way a phone with them already would show them. */
    private fun preloadPhotos(backend: FakeBackend) = runBlocking {
        val posts = backend.friendsTimeline(120, null) + backend.networkTimeline(120, null)
        for (img in social.hop.ui.discover.AroundYou.networkPhotos(posts).flatMap { it.images }) {
            if (!img.available) runCatching { backend.fetchImage(img.hash) }
        }
        Thread.sleep(FakeBackend.FETCH_MS + 600)
    }

    private fun discover(name: String, dark: Boolean, sections: Boolean, sparse: Boolean = false, quiet: Boolean = false) {
        val (base, backend) = container()
        preloadPhotos(backend)
        val container = if (!sparse) base else AppContainer(null, Sparse(backend), MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
        val calls = if (sparse || quiet) emptyList() else listOf(liveCall(backend))
        val jams = if (quiet) flowOf(emptyList()) else container.backend.liveJams()
        rule.setContent {
            App(container, dark) {
                // The same model DiscoverScreen asks for, given a running call.
                hopViewModel(key = "discover-") { DiscoverViewModel(it, null, flowOf(calls), jams) }
                DiscoverScreen()
            }
        }
        waitTag("discover-list")
        runCatching { waitTag(if (sparse) "discover-looking-around" else if (quiet) "live-empty" else "live-jam", 8_000) }
        rule.mainClock.advanceTimeBy(1_500)
        save("$name-top")
        if (!sections) return
        runCatching { list().performScrollToKey("people") }.onSuccess {
            // The mosaic's photos decode off the main thread: wait for them, not a fixed time.
            runCatching {
                rule.waitUntil(20_000) {
                    rule.mainClock.advanceTimeBy(200)
                    rule.onAllNodes(
                        androidx.compose.ui.test.SemanticsMatcher("full image") {
                            it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null }?.startsWith("image-full-") == true
                        },
                        useUnmergedTree = true,
                    ).fetchSemanticsNodes().size >= 6
                }
            }
            rule.mainClock.advanceTimeBy(1_500)
            save("$name-middle")
        }
        runCatching { list().performScrollToKey("groups-title") }.onSuccess {
            runCatching {
                rule.waitUntil(20_000) {
                    rule.onAllNodes(androidx.compose.ui.test.hasText("friends of friends", substring = true), useUnmergedTree = true)
                        .fetchSemanticsNodes().isNotEmpty()
                }
            }
            rule.mainClock.advanceTimeBy(3_000)
            save("$name-bottom")
        }
    }

    @Test fun discoverLight() = discover("97-discover-light", dark = false, sections = true)

    @Test fun discoverDark() = discover("97-discover-dark", dark = true, sections = true)

    @Test
    @Config(qualifiers = "w360dp-h640dp-port-420dpi")
    fun discoverSmallPhone() = discover("97-discover-small", dark = false, sections = true)

    /**
     * profile (#97): "People you may know" with the X on its heading, and the page once the X has
     * put it away: heading and cards go together, leaving no gap behind.
     */
    private fun peopleSection(dark: Boolean) {
        val (container, _) = container()
        val suffix = if (dark) "dark" else "light"
        rule.setContent {
            App(container, dark) {
                hopViewModel(key = "discover-") { DiscoverViewModel(it, null, flowOf(emptyList()), flowOf(emptyList())) }
                DiscoverScreen()
            }
        }
        waitTag("discover-list")
        list().performScrollToKey("people")
        waitTag("people-hide")
        rule.mainClock.advanceTimeBy(1_500)
        save("97-people-section-$suffix")
        rule.onNode(hasTestTag("people-hide")).performClick()
        rule.mainClock.advanceTimeBy(2_000)
        save("97-people-hidden-$suffix")
    }

    @Test fun peopleSectionLight() = peopleSection(dark = false)

    @Test fun peopleSectionDark() = peopleSection(dark = true)

    @Test fun quietLight() = discover("97-live-empty-light", dark = false, sections = false, quiet = true)

    @Test fun quietDark() = discover("97-live-empty-dark", dark = true, sections = false, quiet = true)

    /** Start a Jam from Discover: the choice, then the chat list. */
    private fun startJam(dark: Boolean) {
        val (container, backend) = container()
        val suffix = if (dark) "dark" else "light"
        rule.setContent {
            App(container, dark) {
                hopViewModel(key = "discover-") { DiscoverViewModel(it, null, flowOf(listOf(liveCall(backend)))) }
                DiscoverScreen()
            }
        }
        waitTag("discover-start-jam")
        rule.onNode(hasTestTag("discover-start-jam")).performClick()
        waitTag("jam-in-chat")
        rule.mainClock.advanceTimeBy(1_000)
        save("97-start-jam-$suffix", screen = true)
        rule.onNode(hasTestTag("jam-in-chat")).performClick()
        waitTag("jam-chat-list")
        rule.mainClock.advanceTimeBy(1_000)
        save("97-start-jam-chats-$suffix", screen = true)
    }

    @Test fun startJamLight() = startJam(false)

    @Test fun startJamDark() = startJam(true)

    @Test fun sparseLight() = discover("97-discover-new-user-light", dark = false, sections = false, sparse = true)

    @Test fun sparseDark() = discover("97-discover-new-user-dark", dark = true, sections = false, sparse = true)

    @Test
    @Config(qualifiers = "w360dp-h640dp-port-420dpi")
    fun sparseSmallPhone() = discover("97-discover-new-user-small", dark = false, sections = false, sparse = true)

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
