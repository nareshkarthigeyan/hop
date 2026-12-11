package social.hop.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import social.hop.ui.profile.ProfileLayout
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.ui.compose.ComposeViewModel
import social.hop.ui.discover.DiscoverViewModel
import social.hop.ui.home.HomeViewModel
import social.hop.ui.messages.ChatThreadViewModel
import social.hop.ui.notifications.NotificationsViewModel
import social.hop.ui.profile.ProfileViewModel
import social.hop.ui.thread.ThreadViewModel

@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var backend: FakeBackend
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        backend = FakeBackend({ 1_765_190_000_000L }, dispatcher = dispatcher, startOnboarded = true)
        container = AppContainer(null, backend, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { 1_765_190_000_000L })
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun homeLoadsFriendsAndPaginates() = runTest(dispatcher) {
        val vm = HomeViewModel(container)
        advanceUntilIdle()
        val first = vm.following.state.value
        assertFalse(first.loading)
        assertEquals(20, first.items.size)
        vm.following.loadMore()
        advanceUntilIdle()
        val more = vm.following.state.value
        assertTrue(more.items.size > 20)
        assertEquals(more.items.size, more.items.map { it.rowKey }.toSet().size)
    }

    @Test
    fun homeNeverEmptiesWhileRefreshing() = runTest(dispatcher) {
        // A saved filter (not the default) is the case where Home used to reload from scratch.
        container = AppContainer(null, backend, MemoryPrefs(AppSettings(onboardingDone = true, feedFilter = social.hop.data.FeedFilter.Posts)), isDemo = true, clock = { 1_765_190_000_000L })
        val vm = HomeViewModel(container)
        advanceUntilIdle()
        assertTrue(vm.following.state.value.items.isNotEmpty())
        val seen = mutableListOf<social.hop.ui.common.PagedState>()
        val watch = backgroundScope.launch { vm.following.state.collect { seen += it } }
        vm.following.refresh()
        advanceUntilIdle()
        vm.following.refresh()
        advanceUntilIdle()
        watch.cancel()
        assertTrue(seen.size > 1)
        assertTrue(seen.all { it.items.isNotEmpty() && !it.loading })
    }

    @Test
    fun changingTheFilterStillReloadsHome() = runTest(dispatcher) {
        val vm = HomeViewModel(container)
        advanceUntilIdle()
        vm.setFilter(social.hop.data.FeedFilter.Photos)
        advanceUntilIdle()
        val items = vm.following.state.value.items
        assertFalse(vm.following.state.value.loading)
        assertTrue(items.all(social.hop.data.FeedFilter.Photos::keep))
    }

    @Test
    fun likeIsOptimisticAndPersists() = runTest(dispatcher) {
        val vm = HomeViewModel(container)
        advanceUntilIdle()
        val post = vm.following.state.value.items.first { !it.likedByMe }
        vm.toggleLike(post)
        // Optimistic: visible before the backend has run.
        val local = vm.following.state.value.items.first { it.id == post.id }
        assertTrue(local.likedByMe)
        assertEquals(post.likeCount + 1, local.likeCount)
        advanceUntilIdle()
        assertTrue(backend.thread(post.id).post.likedByMe)
        vm.toggleLike(local)
        advanceUntilIdle()
        assertFalse(backend.thread(post.id).post.likedByMe)
    }

    @Test
    fun composeSendsAndMarksJustPosted() = runTest(dispatcher) {
        val vm = ComposeViewModel(container, null, null)
        advanceUntilIdle()
        assertFalse(vm.state.value.canSend)
        // Past the limit, the overflow flows into a second post of a thread.
        vm.onText("x".repeat(501))
        assertEquals(500, vm.state.value.text.length)
        assertEquals(listOf("x"), vm.state.value.more)
        assertTrue(vm.state.value.canSend)
        vm.removePart(1)
        assertTrue(vm.state.value.more.isEmpty())
        vm.onText("First post on Hop")
        assertTrue(vm.state.value.canSend)
        vm.send()
        advanceUntilIdle()
        assertTrue(vm.state.value.sent)
        val id = container.justPosted.value
        assertNotNull(id)
        assertEquals("First post on Hop", backend.homeTimeline(1).first().text)
        val home = HomeViewModel(container)
        advanceUntilIdle()
        assertEquals(id, home.following.state.value.items.first().id)
        home.trailFinished()
        assertNull(container.justPosted.value)
    }

    @Test
    fun composeTagsSomeoneYouFollow() = runTest(dispatcher) {
        val vm = ComposeViewModel(container, null, null)
        advanceUntilIdle()
        val friend = vm.state.value.people.first()
        vm.onText("hello @")
        assertTrue(vm.state.value.suggestions.isNotEmpty())
        vm.onText("hello @${friend.name.take(2)}")
        vm.tag(vm.state.value.suggestions.first { it.feed == friend.feed })
        assertEquals("hello @${friend.handle} ", vm.state.value.text)
        assertTrue(vm.state.value.suggestions.isEmpty())
        vm.send()
        advanceUntilIdle()
        assertEquals("hello @${friend.handle} ".trim(), backend.homeTimeline(1).first().text)
    }

    @Test
    fun replyShowsInThread() = runTest(dispatcher) {
        val target = backend.homeTimeline(5).first { it.repostedBy == null }
        val compose = ComposeViewModel(container, target.id, null)
        advanceUntilIdle()
        assertEquals(target.id, compose.state.value.replyTo?.id)
        compose.onText("Nice one")
        compose.send()
        advanceUntilIdle()
        val thread = ThreadViewModel(container, target.id)
        advanceUntilIdle()
        assertTrue(thread.state.value.thread!!.replies.any { it.text == "Nice one" })
    }

    @Test
    fun threadLikeUpdatesFocalPost() = runTest(dispatcher) {
        val target = backend.homeTimeline(5).first { !it.likedByMe }
        val vm = ThreadViewModel(container, target.id)
        advanceUntilIdle()
        vm.toggleLike(vm.state.value.thread!!.post)
        assertTrue(vm.state.value.thread!!.post.likedByMe)
        advanceUntilIdle()
        assertTrue(vm.state.value.thread!!.post.likedByMe)
    }

    @Test
    fun discoverFollowsSuggestion() = runTest(dispatcher) {
        val vm = DiscoverViewModel(container, null)
        advanceUntilIdle()
        val s = vm.state.value.suggestions
        assertTrue(s.isNotEmpty())
        assertTrue(s.first().via.isNotEmpty())
        vm.follow(s.first().person)
        assertTrue(vm.state.value.suggestions.first().person.iFollow)
        advanceUntilIdle()
        assertEquals(1, backend.profile(s.first().person.feed).hop)
    }

    @Test
    fun discoverSearchDebounces() = runTest(dispatcher) {
        val vm = DiscoverViewModel(container, null)
        advanceUntilIdle()
        vm.onQuery("tram")
        advanceUntilIdle()
        assertTrue(vm.state.value.results!!.posts.isNotEmpty())
        vm.onQuery("")
        advanceUntilIdle()
        assertNull(vm.state.value.results)
    }

    @Test
    fun chatSendsMessage() = runTest(dispatcher) {
        val maya = backend.feedOf("maya")
        val vm = ChatThreadViewModel(container, maya)
        advanceUntilIdle()
        val before = vm.state.value.items.size
        vm.onDraft("See you Sunday")
        vm.send()
        assertEquals("", vm.state.value.draft)
        advanceUntilIdle()
        val rows = vm.state.value.rows
        assertEquals(before + 1, rows.size)
        val last = (rows.last() as social.hop.ui.messages.ChatRow.Message).item
        assertEquals("See you Sunday", last.text)
        assertTrue(last.fromMe)
    }

    @Test
    fun chatSendsWhatWasTypedEvenIfTheDraftLagged() = runTest(dispatcher) {
        val maya = backend.feedOf("maya")
        val vm = ChatThreadViewModel(container, maya)
        advanceUntilIdle()
        vm.onDraft("See you Sund")
        vm.send("See you Sunday")
        val version = vm.state.value.draftVersion
        // The next message, typed before the first one is back from the store, is never overwritten.
        vm.onDraft("Bring snacks")
        advanceUntilIdle()
        assertEquals("Bring snacks", vm.state.value.draft)
        assertEquals(version, vm.state.value.draftVersion)
        val last = (vm.state.value.rows.last() as social.hop.ui.messages.ChatRow.Message).item
        assertEquals("See you Sunday", last.text)
    }

    @Test
    fun profileFollowToggle() = runTest(dispatcher) {
        val kenji = backend.feedOf("kenji")
        val vm = ProfileViewModel(container, kenji)
        advanceUntilIdle()
        assertEquals(2, vm.state.value.profile!!.hop)
        vm.toggleFollow()
        assertTrue(vm.state.value.profile!!.iFollow)
        advanceUntilIdle()
        assertEquals(1, vm.state.value.profile!!.hop)
        // A profile opens on Posts; Media loads when that tab is selected.
        assertTrue(vm.posts.state.value.items.isNotEmpty())
        vm.startTab(1)
        advanceUntilIdle()
        assertFalse(vm.photos.state.value.loading)
        // Media lists all their media (#40): media-flow posts, quiet photos and posts with pictures; Posts has
        // everything but the media-flow posts.
        assertTrue(vm.posts.state.value.items.none { it.isPhoto && !it.isQuiet })
        assertTrue(vm.photos.state.value.items.all { it.images.isNotEmpty() && it.author.feed == kenji && it.repostedBy == null })
    }

    @Test
    fun aTabAskedForBeforeTheProfileLoadsStartsOnceItHas() = runTest(dispatcher) {
        val kenji = backend.feedOf("kenji")
        val vm = ProfileViewModel(container, kenji)
        // Before load() has run (the swipe-in path can ask this early): no "profile not loaded" error.
        vm.startTab(1)
        advanceUntilIdle()
        val media = vm.photos.state.value
        assertNull(media.error)
        assertFalse(media.loading)
    }

    @Test
    fun aVisitorSeesTheOwnersGridLayout() = runTest(dispatcher) {
        val me = backend.me().feed
        container.prefs.setPhotoGrid(social.hop.data.PhotoGridStyle.Large)
        val mine = ProfileViewModel(container, null)
        advanceUntilIdle()
        // Opening my profile published the layout I chose before it was shared.
        assertEquals(social.hop.data.PhotoGridStyle.Large.code, backend.profileGrid(me))
        val edit = social.hop.ui.settings.EditProfileViewModel(container)
        advanceUntilIdle()
        edit.setGridStyle(social.hop.data.PhotoGridStyle.Square)
        advanceUntilIdle()
        assertEquals(social.hop.data.PhotoGridStyle.Square.code, backend.profileGrid(me))
        // Someone who never chose shows the default.
        val kenji = ProfileViewModel(container, backend.feedOf("kenji"))
        advanceUntilIdle()
        assertEquals(social.hop.data.PhotoGridStyle.Portrait, kenji.ownerGridStyle.value)
    }

    @Test
    fun myProfileOptionsArePublishedWithTheGridAndSurviveIt() = runTest(dispatcher) {
        val me = backend.me().feed
        container.prefs.setPhotoGrid(social.hop.data.PhotoGridStyle.Large)
        ProfileViewModel(container, null)
        advanceUntilIdle()
        val mine = social.hop.ui.settings.EditProfileViewModel(container)
        advanceUntilIdle()
        mine.setMediaFirst(true)
        advanceUntilIdle()
        mine.setHideActivity(true)
        advanceUntilIdle()
        val code = backend.profileGrid(me)
        assertEquals(ProfileLayout(social.hop.data.PhotoGridStyle.Large, mediaFirst = true, hideActivity = true), ProfileLayout.fromCode(code))
        // A new layout keeps the options.
        mine.setGridStyle(social.hop.data.PhotoGridStyle.Square)
        advanceUntilIdle()
        assertEquals(ProfileLayout(social.hop.data.PhotoGridStyle.Square, mediaFirst = true, hideActivity = true), ProfileLayout.fromCode(backend.profileGrid(me)))
        // Opening the profile again reads them back.
        val again = ProfileViewModel(container, null)
        advanceUntilIdle()
        assertTrue(again.layout.value.mediaFirst)
        assertTrue(again.layout.value.hideActivity)
        // Turning one off leaves the other.
        val edit = social.hop.ui.settings.EditProfileViewModel(container)
        advanceUntilIdle()
        assertTrue(edit.state.value.layout.hideActivity)
        edit.setHideActivity(false)
        advanceUntilIdle()
        assertEquals(ProfileLayout(social.hop.data.PhotoGridStyle.Square, mediaFirst = true), ProfileLayout.fromCode(backend.profileGrid(me)))
    }

    @Test
    fun notificationsMarkedReadButStillHighlighted() = runTest(dispatcher) {
        val vm = NotificationsViewModel(container)
        advanceUntilIdle()
        assertTrue(vm.state.value.items.isNotEmpty())
        assertTrue(backend.notifications(100).all { it.read })
    }
}
