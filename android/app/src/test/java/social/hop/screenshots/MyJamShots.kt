package social.hop.screenshots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.data.model.FriendJam
import social.hop.data.model.JamTrack
import social.hop.data.model.LiveJamKind
import social.hop.data.model.Profile
import social.hop.jam.LiveJams
import social.hop.ui.TestData
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopTabs
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.LocalNow
import social.hop.ui.discover.AroundTitle
import social.hop.ui.discover.LiveCarousel
import social.hop.ui.discover.LiveNow
import social.hop.ui.discover.LiveNowCopy
import social.hop.ui.jam.FriendJamsHome
import social.hop.ui.theme.HopTheme

/**
 * 0.9.1: my own Jams in Live now ("Your Jam", Rejoin after I left; "You're in it" while I'm in)
 * and on Home. Run: `./gradlew :app:recordRoborazziDebug --tests 'social.hop.screenshots.MyJamShots'`.
 */
class MyJamShots : ScreenshotTest() {
    private val now = 1_765_400_000_000L
    private val pairs = listOf(6, 0, 4, 9, 2)

    private fun person(i: Int, name: String): Profile = TestData.person(name.substringBefore(' ').lowercase(), name, hop = if (i == 0) 0 else 1)
        .copy(avatarSeed = ByteArray(32) { if (it == 0) pairs[i].toByte() else ((it * 37 + i * 71 + 13) and 0xFF).toByte() }, isMe = i == 0)

    private val me = person(0, "You")
    private val maya = person(1, "Maya Fern")
    private val kenji = person(2, "Kenji Oak")
    private val aria = person(3, "Aria Stone")

    private fun track(title: String, artist: String, by: Profile) = JamTrack(1, "kJQP7kiw5Fk", title, artist, 215_000, by)

    /** Mine, which I left while Maya and Kenji stay in it; and Aria's. */
    private val left = listOf(
        FriendJam("r1", me, "Late night", track("Get Lucky", "Daft Punk", me), true, listOf(maya, kenji), canJoin = true, joined = false, now - 600_000, now - 20_000),
        FriendJam("r2", aria, "Focus", track("Weightless", "Marconi Union", aria), true, listOf(aria), canJoin = true, joined = false, now - 3_600_000, now - 60_000),
    )

    /** Mine, with me in it. */
    private val joined = listOf(left[0].copy(listeners = listOf(me, maya, kenji), joined = true), left[1])

    private fun container(list: List<FriendJam>): AppContainer {
        val c = AppContainer(null, FakeBackend(), MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
        c.jam.previewFriends(list)
        return c
    }

    @Composable
    private fun Screen(list: List<FriendJam>) {
        val c = container(list)
        CompositionLocalProvider(LocalAppContainer provides c, LocalNow provides now) {
            Column(Modifier.fillMaxSize().background(HopTheme.colors.background).statusBarsPadding()) {
                HopTopBar("Discover", centered = true)
                val items = LiveNow.items(emptyList(), list.map(LiveJams::of), me.feed)
                AroundTitle("Live now", LiveNowCopy.subtitle(items.size, 0))
                LiveCarousel(items, onOpen = {}, onJoin = {})
                HopTopBar("Home", centered = true)
                HopTabs(listOf("Friends", "Network"), 0, onSelect = {})
                FriendJamsHome()
            }
        }
    }

    @Test
    fun yourJamAfterLeaving() {
        check(LiveJams.of(left[0]).let { it.mine && it.kind == LiveJamKind.Personal })
        shots("091-your-jam-rejoin") { Screen(left) }
    }

    @Test
    fun yourJamJoined() = shots("091-your-jam-joined") { Screen(joined) }
}
