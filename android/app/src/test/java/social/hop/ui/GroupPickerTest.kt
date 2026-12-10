package social.hop.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.ui.messages.GroupPicker
import social.hop.ui.messages.reachablePeople

/** The New group picker lists every friend you can message, and nobody else. */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupPickerTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun aFriendWithNoKnownHopIsStillListedAndStrangersNeverAre() {
        val tulip = TestData.person("tulip", "Radiant Tulip", hop = null) // a friend the graph hasn't placed yet
        val maya = TestData.person("maya", "Maya Lin")
        val blocked = TestData.person("bo", "Bo Blocked").copy(blocked = true)
        val me = TestData.person("me", "Me", hop = 0)
        val got = GroupPicker.candidates(listOf(tulip, maya, maya, blocked, me), exclude = emptySet())
        assertEquals(listOf("Maya Lin", "Radiant Tulip"), got.map { it.name })
        assertEquals(listOf("Radiant Tulip"), GroupPicker.candidates(listOf(tulip, maya), setOf(maya.feed)).map { it.name })
    }

    @Test
    fun thePickerOnTheDemoNetworkIsExactlyMyFriends() = runTest(dispatcher) {
        val now = 1_765_190_000_000L
        val backend = FakeBackend({ now }, dispatcher = dispatcher, startOnboarded = true)
        val container = AppContainer(null, backend, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
        val me = backend.me().feed
        val friends = backend.friends(me).filter { !it.blocked }.map { it.feed }.toSet()
        val picked = reachablePeople(container, emptySet()).map { it.feed }.toSet()
        assertTrue(friends.isNotEmpty())
        assertEquals(friends, picked)
        // People I may know, and people who follow me without being friends, are not in it.
        val strangers = backend.suggestions(50).map { it.feed } + backend.followers(me).filter { it.feed !in friends }.map { it.feed }
        assertTrue(strangers.isNotEmpty())
        assertTrue(strangers.none { it in picked })
    }
}
