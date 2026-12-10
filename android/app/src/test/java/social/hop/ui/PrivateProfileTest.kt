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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.data.model.HopException
import social.hop.data.model.ImageInput
import social.hop.ui.profile.PrivateProfile
import social.hop.ui.settings.EditProfileViewModel

/** #76: private profiles: who sees a profile's media, and the setting in Edit profile. */
@OptIn(ExperimentalCoroutinesApi::class)
class PrivateProfileTest {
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
    fun onlyFriendsSeeAPrivateProfilesMedia() {
        val stranger = TestData.person("rowan", hop = 2)
        val following = stranger.copy(iFollow = true)
        val follower = stranger.copy(followsMe = true)
        val friend = stranger.copy(iFollow = true, followsMe = true)
        val me = TestData.person("me", hop = 0)
        for (p in listOf(stranger, following, follower)) assertTrue(PrivateProfile.locked(p, private = true))
        assertFalse(PrivateProfile.locked(friend, private = true))
        assertFalse(PrivateProfile.locked(me, private = true))
        // A public profile is never locked.
        for (p in listOf(stranger, following, follower, friend, me)) assertFalse(PrivateProfile.locked(p, private = false))
    }

    @Test
    fun theLockedNoteSaysWhatWouldOpenIt() {
        val p = TestData.person("maya", name = "Maya Rao", hop = 2)
        assertEquals("Maya's media is for friends", PrivateProfile.lockedTitle(p))
        assertEquals("Once Maya accepts your friend request, it shows up here.", PrivateProfile.lockedBody(p.copy(iFollow = true)))
        assertEquals("Accept their friend request, and it shows up here.", PrivateProfile.lockedBody(p.copy(followsMe = true)))
        assertEquals("Once you're friends, it shows up here. Posts stay public.", PrivateProfile.lockedBody(p))
    }

    @Test
    fun theSwitchPublishesAndShowsAtOnce() = runTest(dispatcher) {
        val vm = EditProfileViewModel(container)
        advanceUntilIdle()
        val me = backend.me().feed
        assertFalse(vm.state.value.private)
        vm.setPrivate(true)
        assertTrue("shows before it's published", vm.state.value.private)
        advanceUntilIdle()
        assertTrue(backend.profilePrivate(me))
        vm.setPrivate(false)
        advanceUntilIdle()
        assertFalse(backend.profilePrivate(me))
        assertFalse(vm.state.value.private)
    }

    @Test
    fun theSwitchGoesBackWhenItCantBePublished() = runTest(dispatcher) {
        val failing = object : social.hop.data.HopBackend by backend {
            override suspend fun setProfilePrivate(private: Boolean) = throw HopException.Invalid("offline")
        }
        val c = AppContainer(null, failing, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { 1_765_190_000_000L })
        val vm = EditProfileViewModel(c)
        advanceUntilIdle()
        vm.setPrivate(true)
        advanceUntilIdle()
        assertFalse(vm.state.value.private)
    }

    @Test
    fun aPrivateProfilesPhotosReachFriendsOnly() = runTest(dispatcher) {
        // Fern (demo) is private and I follow her without being her friend: her photos stay sealed to me.
        val fern = backend.feedOf("fern")
        assertTrue(backend.profilePrivate(fern))
        assertFalse(backend.profile(fern).let { it.iFollow && it.followsMe })
        assertTrue(backend.postsBy(fern, 100, null).none { it.isPhoto })
        // Mine, private: I still see my own media.
        backend.setProfilePrivate(true)
        val photo = backend.postPhoto("lake", listOf(ImageInput(ByteArray(8) { 1 }, ByteArray(8), 10, 10, "image/webp")), false)
        assertTrue(backend.postsBy(backend.me().feed, 100, null).any { it.id == photo.id })
    }
}
