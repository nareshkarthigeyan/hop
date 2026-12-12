package social.hop.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import social.hop.data.GroupJoinState
import social.hop.data.PublicGroup
import social.hop.data.fake.FakeBackend
import social.hop.data.model.PostImage
import social.hop.ui.discover.AroundYou
import social.hop.ui.discover.Suggestion

/** profile (#97): Discover as "around you": who shows, in what order, and the words that say why. */
@OptIn(ExperimentalCoroutinesApi::class)
class AroundYouTest {
    private val maya = TestData.person("maya", "Maya Lin")
    private val theo = TestData.person("theo", "Theo Park")
    private val ama = TestData.person("ama", "Ama Mensah")
    private val fof = TestData.person("rui", "Rui Costa", hop = 2)
    private val me = TestData.person("me", "Me Myself", hop = 0)
    private val img = PostImage("h", 4, 3, ByteArray(0), available = true)

    @Test
    fun popularSaysWhoLikedOrReposted() {
        assertEquals("Liked by Maya", AroundYou.popularLabel(listOf(maya), emptyList()))
        assertEquals("Liked by Maya and Theo", AroundYou.popularLabel(listOf(maya, theo), emptyList()))
        assertEquals("Reposted by Theo", AroundYou.popularLabel(emptyList(), listOf(theo)))
        assertEquals("Liked by 3 friends", AroundYou.popularLabel(listOf(maya, theo, ama), emptyList()))
        // Someone who did both counts once.
        assertEquals("Liked and reposted by Maya and Theo", AroundYou.popularLabel(listOf(maya, theo), listOf(maya)))
        assertEquals("Liked and reposted by 3 friends", AroundYou.popularLabel(listOf(maya, theo), listOf(ama)))
    }

    @Test
    fun networkPhotosAreOthersMediaNewestFirstAndNeverQuietOrReposts() {
        val a = TestData.post("a", maya, 10).copy(images = listOf(img))
        val b = TestData.post("b", fof, 30).copy(images = listOf(img))
        val photo = TestData.post("p", fof, 20).copy(images = listOf(img), isPhoto = true)
        val quiet = TestData.post("q", maya, 40).copy(images = listOf(img), isPhoto = true, isQuiet = true)
        val mine = TestData.post("m", me, 50).copy(images = listOf(img))
        val repost = TestData.post("a", maya, 10, repostedBy = theo).copy(images = listOf(img))
        val text = TestData.post("t", maya, 60)
        val gone = TestData.post("g", maya, 70).copy(images = listOf(img), text = null)
        val got = AroundYou.networkPhotos(listOf(a, b, photo, quiet, mine, repost, text, gone))
        assertEquals(listOf("b", "p", "a"), got.map { it.id })
        val many = (1..20).map { TestData.post("x$it", fof, it.toLong()).copy(images = listOf(img)) }
        assertEquals(9, AroundYou.networkPhotos(many).size)
        assertEquals("x20", AroundYou.networkPhotos(many).first().id)
    }

    @Test
    fun sharedLinksAreFriendsLinksThisWeekOncePerAddress() {
        val now = 100L * AroundYou.WEEK_MS
        val day = AroundYou.WEEK_MS / 7
        val posts = listOf(
            TestData.post("1", maya, now - day, text = "Read this https://example.com/story"),
            TestData.post("2", theo, now - 2 * day, text = "Same one: https://example.com/story/"),
            TestData.post("3", theo, now - 3 * day, text = "no link here"),
            TestData.post("4", fof, now - day, text = "https://friend-of-friend.example"),
            TestData.post("5", ama, now - 8 * day, text = "old https://old.example"),
            TestData.post("6", ama, now - 4 * day, text = "javascript:alert(1) and ftp://x.example"),
            TestData.post("7", ama, now - 5 * day, text = "Map: https://www.maps.example/place"),
        )
        val got = AroundYou.sharedLinks(posts, now)
        assertEquals(listOf("1", "7"), got.map { it.post.id })
        assertEquals("example.com/story", AroundYou.shortUrl(got[0].url))
        assertEquals("maps.example/place", AroundYou.shortUrl(got[1].url))
    }

    @Test
    fun aGroupSaysItsSizeWhoRunsItAndWhatTheButtonDoes() {
        fun g(by: social.hop.data.model.Profile, n: Int, approval: Boolean, state: GroupJoinState) =
            PublicGroup("g", "Zine swap", n, approval, by, 0, state, "hopg1.x")
        assertEquals("1 member · Run by Maya", AroundYou.groupLine(g(maya, 1, false, GroupJoinState.None)))
        assertEquals("12 members · Run by Rui, a friend of a friend", AroundYou.groupLine(g(fof, 12, false, GroupJoinState.None)))
        assertEquals("3 members · Yours", AroundYou.groupLine(g(me, 3, false, GroupJoinState.Member)))
        assertEquals("Join", AroundYou.groupButton(g(maya, 3, false, GroupJoinState.None)))
        assertEquals("Ask", AroundYou.groupButton(g(maya, 3, true, GroupJoinState.None)))
        assertEquals("Requested", AroundYou.groupButton(g(maya, 3, true, GroupJoinState.Requested)))
        assertEquals("Open", AroundYou.groupButton(g(maya, 3, true, GroupJoinState.Member)))
    }

    @Test
    fun headerSaysHowManyFriendsAndWhoIsOn() {
        assertEquals("No friends yet", AroundYou.headerLine(0, 0))
        assertEquals("1 friend", AroundYou.headerLine(1, 0))
        assertEquals("12 friends · 3 online now", AroundYou.headerLine(12, 3))
        assertEquals("Friend of a friend", AroundYou.mutualLine(0))
        assertEquals("3 mutual", AroundYou.mutualLine(3))
    }

    @Test
    fun aNearlyEmptyPageGetsTheWelcome() {
        assertTrue(AroundYou.isSparse(0, 0))
        assertTrue(AroundYou.isSparse(1, 1))
        assertEquals(false, AroundYou.isSparse(2, 0))
        assertEquals(false, AroundYou.isSparse(0, 2))
    }

    @Test
    fun onlineLineCountsFriends() {
        assertEquals("1 friend is connected to you right now.", AroundYou.onlineLine(1))
        assertEquals("4 friends are connected to you right now.", AroundYou.onlineLine(4))
    }

    // ---- profile (#97): "People you may know" collapses when it is cleared ----

    private fun suggestion(p: social.hop.data.model.Profile) = Suggestion(p, emptyList())

    private val now = 1_765_400_000_000L

    @Test
    fun clearingEveryCardHidesTheWholeSection() {
        val all = listOf(maya, theo, fof).map(::suggestion)
        assertTrue("shows with cards", AroundYou.showPeople(AroundYou.peopleToShow(all, emptySet()), 0, now))

        // Put two away: the third moves up and the section stays.
        val someAway = setOf(maya.feed, theo.feed)
        val left = AroundYou.peopleToShow(all, someAway)
        assertEquals(listOf(fof.feed), left.map { it.person.feed })
        assertTrue("still one card", AroundYou.showPeople(left, 0, now))

        // Put the last one away: nothing to show, so the section goes, heading and all.
        val allAway = all.map { it.person.feed }.toSet()
        val none = AroundYou.peopleToShow(all, allAway)
        assertTrue("no cards left", none.isEmpty())
        assertTrue("section hidden", !AroundYou.showPeople(none, 0, now))
    }

    @Test
    fun onlyTenCardsShowButPuttingThemAwayLetsTheRestUp() {
        val many = (1..14).map { suggestion(TestData.person("p$it", "Person $it", hop = 2)) }
        assertEquals(AroundYou.PEOPLE_CARDS, AroundYou.peopleToShow(many, emptySet()).size)
        // The ten shown put away: the remaining four come up, so the section does not vanish early.
        val away = AroundYou.peopleToShow(many, emptySet()).map { it.person.feed }.toSet()
        assertEquals(4, AroundYou.peopleToShow(many, away).size)
    }

    @Test
    fun theXKeepsTheSectionQuietThenANewFaceBringsItBack() {
        val all = listOf(maya, theo).map(::suggestion)
        val away = all.map { it.person.feed }.toSet()

        // The X puts away everyone it was showing and records when: nothing to show, so it is hidden.
        assertTrue("hidden right after", !AroundYou.showPeople(AroundYou.peopleToShow(all, away), now, now))

        // A new face inside the quiet week does not bring it back.
        val plusNew = all + suggestion(ama)
        assertTrue("quiet for a week", !AroundYou.showPeople(AroundYou.peopleToShow(plusNew, away), now, now + 1))
        val almost = now + AroundYou.PEOPLE_QUIET_MS - 1
        assertTrue("still quiet", !AroundYou.showPeople(AroundYou.peopleToShow(plusNew, away), now, almost))

        // After the week, a face I never put away brings it back.
        val later = now + AroundYou.PEOPLE_QUIET_MS
        assertTrue("back with someone new", AroundYou.showPeople(AroundYou.peopleToShow(plusNew, away), now, later))
        // ...but not if everyone on offer is still someone I put away.
        assertTrue("nobody new", !AroundYou.showPeople(AroundYou.peopleToShow(all, away), now, later))
    }

    @Test
    fun puttingPeopleAwayIsRememberedAcrossRestarts() {
        val store = social.hop.data.feed.FeedLocalStore()
        store.putPersonAway(maya.feed)
        store.hidePeopleSection(listOf(theo.feed), now)
        val saved = store.state.value
        assertEquals(setOf(maya.feed, theo.feed), saved.peopleAway)
        assertEquals(now, saved.peopleHiddenAt)

        // What a restart reads back: the same choice, through the DataStore codec.
        val prefs = androidx.datastore.preferences.core.mutablePreferencesOf()
        social.hop.data.feed.FeedLocalCodec.encode(prefs, saved)
        val back = social.hop.data.feed.FeedLocalCodec.decode(prefs)
        assertEquals(saved.peopleAway, back.peopleAway)
        assertEquals(saved.peopleHiddenAt, back.peopleHiddenAt)
    }
}

/** profile (#97): the Discover screen's model fills every part from the demo network. */
@OptIn(ExperimentalCoroutinesApi::class)
class AroundYouViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun discoverFillsAroundYouAndJoinsAPublicGroup() = runTest(dispatcher) {
        val now = 1_765_190_000_000L
        val backend = FakeBackend({ now }, dispatcher = dispatcher, startOnboarded = true)
        val container = social.hop.AppContainer(null, backend, social.hop.data.MemoryPrefs(social.hop.data.AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
        val vm = social.hop.ui.discover.DiscoverViewModel(container, null)
        advanceTimeBy(5_000); runCurrent()
        val s = vm.state.value
        assertTrue("online", s.online.isNotEmpty())
        assertTrue("online are friends", s.online.all { it.hop == 1 })
        assertTrue("popular", s.popular.isNotEmpty())
        assertTrue("popular says why", s.popular.all { it.likedBy.isNotEmpty() || it.repostedBy.isNotEmpty() })
        assertTrue("popular never mine", s.popular.none { it.post.author.isMe })
        // The most friends first.
        val counts = s.popular.map { (it.likedBy + it.repostedBy).distinctBy { p -> p.feed }.size }
        assertEquals(counts.sortedDescending(), counts)
        assertTrue("photos are others'", s.photos.none { it.author.isMe })
        assertTrue("groups", s.groups.isNotEmpty())

        val open = s.groups.first { !it.approval && it.state == GroupJoinState.None }
        vm.joinGroup(open)
        advanceTimeBy(5_000); runCurrent()
        assertEquals(GroupJoinState.Member, vm.state.value.groups.first { it.groupId == open.groupId }.state)
        val ask = vm.state.value.groups.first { it.approval && it.state == GroupJoinState.None }
        vm.joinGroup(ask)
        advanceTimeBy(5_000); runCurrent()
        assertEquals(GroupJoinState.Requested, vm.state.value.groups.first { it.groupId == ask.groupId }.state)
        // Live Jams refresh on a timer forever; stop the screen so runTest can finish.
        vm.viewModelScope.cancel()
    }
}
