package social.hop.screenshots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.data.model.FriendJam
import social.hop.data.model.JamTrack
import social.hop.data.model.Profile
import social.hop.ui.TestData
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopTabs
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.LocalNow
import social.hop.ui.jam.FriendJamBar
import social.hop.ui.jam.FriendJamsHome
import social.hop.ui.jam.JamPersonalSheetContent
import social.hop.ui.theme.HopTheme

/** #92: friends' personal Jams on Home, a profile and a chat, and starting one. Fake state. */
class FriendJamsShowcaseTest : ScreenshotTest() {
    private val now = 1_765_400_000_000L
    private val pairs = listOf(6, 0, 4, 9, 2)

    private fun person(i: Int, name: String): Profile = TestData.person(name.substringBefore(' ').lowercase(), name, hop = if (i == 0) 0 else 1)
        .copy(avatarSeed = ByteArray(32) { if (it == 0) pairs[i].toByte() else ((it * 37 + i * 71 + 13) and 0xFF).toByte() }, isMe = i == 0)

    private val me = person(0, "You")
    private val maya = person(1, "Maya Fern")
    private val kenji = person(2, "Kenji Oak")
    private val aria = person(3, "Aria Stone")
    private val leo = person(4, "Leo Brook")

    private fun track(title: String, artist: String, by: Profile) = JamTrack(1, "kJQP7kiw5Fk", title, artist, 215_000, by)

    private val jams = listOf(
        FriendJam("r1", maya, "Sunday", track("Get Lucky", "Daft Punk", maya), true, listOf(maya, kenji, aria), canJoin = true, joined = false, now - 600_000, now - 20_000),
        FriendJam("r2", leo, "Focus", track("Weightless", "Marconi Union", leo), true, listOf(leo), canJoin = false, joined = false, now - 3_600_000, now - 60_000),
    )

    private fun container(list: List<FriendJam>, show: Boolean = true): AppContainer {
        val c = AppContainer(null, FakeBackend(), MemoryPrefs(AppSettings(onboardingDone = true, jamShowFriends = show)), isDemo = true, clock = { now })
        c.jam.previewFriends(list)
        return c
    }

    @Composable
    private fun Screen(c: AppContainer, content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalAppContainer provides c, LocalNow provides now) {
            Column(Modifier.fillMaxSize().background(HopTheme.colors.background).statusBarsPadding()) { content() }
        }
    }

    @Test
    fun home() {
        val c = container(jams)
        shots("friend-jams-home") {
            Screen(c) {
                HopTopBar("Hop", centered = true)
                HopTabs(listOf("Friends", "Network"), 0, onSelect = {})
                FriendJamsHome()
                Text("…posts", Modifier.padding(16.dp), color = HopTheme.colors.tertiary)
            }
        }
    }

    @Test
    fun joined() {
        val c = container(listOf(jams[0].copy(listeners = jams[0].listeners + me, joined = true)))
        shots("friend-jams-joined") { Screen(c) { FriendJamsHome() } }
    }

    @Test
    fun profileAndChat() {
        val c = container(jams)
        shots("friend-jam-profile") { Screen(c) { HopTopBar(maya.name, onBack = {}); FriendJamBar(listOf(maya.feed), divider = false) } }
        shots("friend-jam-chat") { Screen(c) { HopTopBar(leo.name, onBack = {}); FriendJamBar(listOf(leo.feed)) } }
    }

    @Test
    fun start() {
        shots("jam-personal-start") { Screen(container(emptyList())) { Box(Modifier.padding(20.dp)) { JamPersonalSheetContent(onDismiss = {}) } } }
        shots("jam-personal-start-hidden") { Screen(container(emptyList(), show = false)) { Box(Modifier.padding(20.dp)) { JamPersonalSheetContent(onDismiss = {}) } } }
    }
}
