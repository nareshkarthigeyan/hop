package social.hop.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.ProfileLink
import social.hop.data.fake.FakeBackend
import social.hop.ui.profile.LinksEditViewModel
import social.hop.ui.profile.chipLabel
import social.hop.ui.profile.linksLine

/** #106: editing the link list, and what a profile shows. */
@OptIn(ExperimentalCoroutinesApi::class)
class LinksEditTest {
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

    private fun TestScope.idle() = advanceUntilIdle()

    @Test
    fun addReorderTitleRemoveAndSave() = runTest(dispatcher) {
        val vm = LinksEditViewModel(container)
        idle()
        assertTrue(vm.state.value.links.isEmpty())
        assertEquals("Hop only keeps web, email and UPI links", vm.put("javascript:alert(1)", ""))
        assertNull(vm.put("github.com/me", ""))
        assertNull(vm.put("me@example.com", " Mail "))
        assertEquals("That link is already there", vm.put("https://github.com/me", ""))
        assertEquals(listOf("https://github.com/me", "mailto:me@example.com"), vm.state.value.links.map { it.url })
        assertEquals("Mail", vm.state.value.links[1].title)
        assertTrue(vm.state.value.dirty)
        vm.move(1, 0)
        assertEquals("mailto:me@example.com", vm.state.value.links[0].url)
        vm.move(0, 5) // out of range: nothing happens
        assertEquals("mailto:me@example.com", vm.state.value.links[0].url)
        assertNull(vm.put("https://github.com/me", "Code", index = 1))
        assertEquals("Code", vm.state.value.links[1].title)
        vm.save()
        idle()
        assertTrue(vm.state.value.done)
        assertFalse(vm.state.value.dirty)
        val me = backend.me().feed
        assertEquals(listOf(ProfileLink("mailto:me@example.com", "Mail"), ProfileLink("https://github.com/me", "Code")), backend.profileLinks(me))

        // Another editor opens on what was saved; removing all clears them.
        val again = LinksEditViewModel(container)
        idle()
        assertEquals(2, again.state.value.links.size)
        again.remove(0)
        again.remove(0)
        again.save()
        idle()
        assertTrue(backend.profileLinks(me).isEmpty())
    }

    @Test
    fun atMostTenLinks() = runTest(dispatcher) {
        val vm = LinksEditViewModel(container)
        idle()
        repeat(10) { assertNull(vm.put("https://example.com/$it", "")) }
        assertEquals("Up to 10 links", vm.put("https://example.com/11", ""))
        assertEquals(10, vm.state.value.links.size)
    }

    @Test
    fun chipsAndRowsSayLittle() {
        assertEquals("naresh", chipLabel(ProfileLink("https://github.com/naresh")))
        assertEquals("Films", chipLabel(ProfileLink("https://letterboxd.com/maya", "Films")))
        assertEquals("maya.dev", chipLabel(ProfileLink("https://maya.dev")))
        assertEquals("YouTube", chipLabel(ProfileLink("https://www.youtube.com/watch?v=1")))
        assertEquals("a@b.co", chipLabel(ProfileLink("mailto:a@b.co")))
        assertEquals("Add GitHub, a website, a playlist…", linksLine(emptyList()))
        assertEquals("GitHub · naresh and 1 more", linksLine(listOf(ProfileLink("https://github.com/naresh"), ProfileLink("https://a.co"))))
    }

    @Test
    fun demoPeopleHaveLinksOnTheirProfiles() = runTest(dispatcher) {
        val maya = backend.search("Maya Okafor").people.first().feed
        val links = backend.profileLinks(maya)
        assertTrue(links.isNotEmpty())
        links.forEach { assertTrue(it.url, social.hop.data.ProfileLinks.isValid(it.url)) }
        assertNull(social.hop.data.ProfileLinks.problem(links))
    }
}
