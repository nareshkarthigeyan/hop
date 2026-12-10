package social.hop.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.PhotoGridStyle
import social.hop.data.fake.FakeBackend
import social.hop.data.model.ImageInput
import social.hop.ui.profile.AlbumsViewModel
import social.hop.ui.profile.ArchiveViewModel
import social.hop.ui.profile.ProfileLayout
import social.hop.ui.settings.EditProfileViewModel
import social.hop.ui.settings.albumsLine

/** #102: Edit profile holds every profile setting. */
@OptIn(ExperimentalCoroutinesApi::class)
class EditProfileTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var backend: FakeBackend
    private lateinit var container: AppContainer
    private var n = 0
    private fun image() = ImageInput(ByteArray(8) { (n++).toByte() }, ByteArray(8), 10, 10, "image/webp")

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        backend = FakeBackend({ 1_765_190_000_000L }, dispatcher = dispatcher, startOnboarded = true)
        container = AppContainer(null, backend, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { 1_765_190_000_000L })
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun nameAndBioWaitForSaveAndOnlyChangesCountAsUnsaved() = runTest(dispatcher) {
        val vm = EditProfileViewModel(container)
        advanceUntilIdle()
        val me = backend.me()
        assertFalse(vm.state.value.dirty)
        vm.onName(me.displayName.orEmpty() + "  ") // trailing spaces are not a change
        assertFalse(vm.state.value.dirty)
        vm.onName("Mira Quill")
        assertTrue(vm.state.value.dirty)
        assertEquals(me.displayName, backend.me().displayName) // nothing published yet
        vm.save()
        advanceUntilIdle()
        assertTrue(vm.state.value.saved)
        assertEquals("Mira Quill", backend.me().displayName)
    }

    @Test
    fun saveWithNothingTypedJustCloses() = runTest(dispatcher) {
        val before = backend.me()
        val vm = EditProfileViewModel(container)
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()
        assertTrue(vm.state.value.saved)
        assertEquals(before.displayName, backend.me().displayName)
        assertEquals(before.bio, backend.me().bio)
    }

    @Test
    fun layoutSwitchesPublishAtOnceAndKeepEachOther() = runTest(dispatcher) {
        val me = backend.me().feed
        val vm = EditProfileViewModel(container)
        advanceUntilIdle()
        vm.setMediaFirst(true)
        advanceUntilIdle()
        vm.setGridStyle(PhotoGridStyle.Large)
        advanceUntilIdle()
        vm.setHideActivity(true)
        advanceUntilIdle()
        assertEquals(ProfileLayout(PhotoGridStyle.Large, mediaFirst = true, hideActivity = true), ProfileLayout.fromCode(backend.profileGrid(me)))
        assertEquals(PhotoGridStyle.Large, container.photoGrid.value)
        // A second screen reads the same back.
        val again = EditProfileViewModel(container)
        advanceUntilIdle()
        assertTrue(again.state.value.layout.mediaFirst)
        assertTrue(again.state.value.layout.hideActivity)
    }

    @Test
    fun albumsAreMadeRenamedShownFirstAndDeletedFromEditProfile() = runTest(dispatcher) {
        val me = backend.me().feed
        val a = backend.postPhoto("one", listOf(image()))
        val b = backend.postPhoto("two", listOf(image()))
        val vm = AlbumsViewModel(container)
        advanceUntilIdle()
        assertFalse(vm.state.value.loading)
        val start = vm.state.value.albums.size
        vm.loadChoices()
        advanceUntilIdle()
        assertTrue(vm.state.value.choices!!.map { it.id }.containsAll(listOf(a.id, b.id)))
        vm.create("Trips", vm.state.value.choices!!.filter { it.id == a.id || it.id == b.id })
        advanceUntilIdle()
        assertEquals(start + 1, vm.state.value.albums.size)
        assertEquals(2, vm.state.value.albums.first { it.name == "Trips" }.count)
        vm.showFirst("Trips")
        advanceUntilIdle()
        assertEquals("Trips", vm.state.value.shownFirst)
        assertEquals("Trips", backend.defaultAlbum(me))
        vm.rename("Trips", "Summer")
        advanceUntilIdle()
        assertTrue(vm.state.value.albums.any { it.name == "Summer" })
        assertEquals("Summer", vm.state.value.shownFirst) // the choice follows the rename
        vm.delete("Summer")
        advanceUntilIdle()
        assertTrue(vm.state.value.albums.none { it.name == "Summer" })
        assertNull(vm.state.value.shownFirst)
        // The media itself stays.
        assertTrue(backend.postsBy(me, 50, null).any { it.id == a.id })
    }

    @Test
    fun archivedMediaCanBePutBack() = runTest(dispatcher) {
        val me = backend.me().feed
        val p = backend.postPhoto("hidden", listOf(image()))
        backend.archivePost(p.id)
        val vm = ArchiveViewModel(container)
        advanceUntilIdle()
        assertEquals(listOf(p.id), vm.archived.state.value.items.map { it.id })
        vm.unarchive(vm.archived.state.value.items.first())
        advanceUntilIdle()
        assertTrue(vm.archived.state.value.items.isEmpty())
        assertTrue(backend.archivedPosts(20, null).isEmpty())
        assertTrue(backend.postsBy(me, 50, null).any { it.id == p.id })
    }

    @Test
    fun albumsLineReadsNaturally() {
        assertEquals("Group your media into pages on your profile", albumsLine(emptyList()))
        assertEquals("1 album", albumsLine(listOf(social.hop.data.model.PhotoAlbum("A", 1))))
        assertEquals("2 albums", albumsLine(listOf(social.hop.data.model.PhotoAlbum("A", 1), social.hop.data.model.PhotoAlbum("B", 3))))
    }
}
