package social.hop.onboarding

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.ui.onboarding.FriendMode
import social.hop.ui.onboarding.OnboardingStep
import social.hop.ui.onboarding.OnboardingViewModel
import social.hop.ui.onboarding.PermissionProbe

@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val now = 1_765_190_000_000L
    private lateinit var backend: FakeBackend
    private lateinit var prefs: MemoryPrefs
    private lateinit var container: AppContainer

    /** A tiny JPEG header: FakeBackend only sniffs the magic bytes. */
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)

    private val askBoth = object : PermissionProbe {
        override fun notificationsNeeded() = true
        override fun batteryNeeded() = true
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        backend = FakeBackend({ now }, dispatcher = dispatcher)
        prefs = MemoryPrefs()
        container = AppContainer(null, backend, prefs, isDemo = true, clock = { now })
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm(probe: PermissionProbe = PermissionProbe.None) = OnboardingViewModel(container, probe)

    @Test
    fun withoutAnInviteCreateThenSkipEverything() = runTest(dispatcher) {
        val vm = vm()
        advanceUntilIdle()
        vm.create()
        advanceUntilIdle()
        assertEquals(OnboardingStep.Profile, vm.state.value.step)
        assertNotNull(vm.state.value.me)
        vm.saveProfile()
        advanceUntilIdle()
        assertEquals(OnboardingStep.FirstFriend, vm.state.value.step)
        // The friend step already has my invite ready for "Show my code".
        assertTrue(vm.state.value.myCode!!.startsWith("hop1."))
        vm.advance() // Skip for now
        advanceUntilIdle()
        assertEquals(OnboardingStep.Guidelines, vm.state.value.step)
        vm.advance()
        advanceUntilIdle()
        assertTrue(vm.state.value.done)
        assertTrue(prefs.current().onboardingDone)
        assertTrue(container.starter.current().checklistActive)
    }

    @Test
    fun pastingAnInviteOnTheFriendStepMakesAFriend() = runTest(dispatcher) {
        val vm = vm()
        vm.create()
        advanceUntilIdle()
        vm.saveProfile()
        advanceUntilIdle()
        vm.setFriendMode(FriendMode.Paste)
        vm.onInvite("Join me! " + vm.demoInvite())
        vm.accept()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(OnboardingStep.FriendMade, s.step)
        assertNotNull(s.friend)
        assertTrue(s.ctx.friendMade)
        assertTrue(backend.me().followingCount > 0)
        vm.advance()
        advanceUntilIdle()
        assertEquals(OnboardingStep.Guidelines, vm.state.value.step)
    }

    @Test
    fun aBadInviteStaysOnTheFriendStepWithTheError() = runTest(dispatcher) {
        val vm = vm()
        vm.create()
        advanceUntilIdle()
        vm.saveProfile()
        advanceUntilIdle()
        vm.onInvite("hop1.!!!!")
        vm.accept()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(OnboardingStep.FirstFriend, s.step)
        assertEquals(FriendMode.Paste, s.friendMode)
        assertNotNull(s.inviteError)
        assertNull(s.friend)
    }

    @Test
    fun openedFromAnInviteItIsAcceptedAutomatically() = runTest(dispatcher) {
        // The link arrived before onboarding started (MainActivity sets pendingInvite).
        container.pendingInvite.value = OnboardingViewModel(container).demoInvite()
        val vm = vm(askBoth)
        advanceUntilIdle()
        assertTrue(vm.state.value.ctx.hasInvite)
        // Remembered on disk too, in case the process restarts mid-onboarding.
        assertNotNull(container.starter.current().pendingInvite)
        vm.create()
        advanceUntilIdle()
        assertEquals(OnboardingStep.Profile, vm.state.value.step)
        // Accepted in the background while the profile step is up.
        assertNotNull(vm.state.value.friend)
        vm.saveProfile()
        advanceUntilIdle()
        assertEquals(OnboardingStep.FriendMade, vm.state.value.step)
        assertNull(container.pendingInvite.value)
        assertNull(container.starter.current().pendingInvite)
        vm.advance()
        assertEquals(OnboardingStep.Notifications, vm.state.value.step)
        vm.skipPermission()
        assertEquals(OnboardingStep.Battery, vm.state.value.step)
        vm.skipPermission()
        assertEquals(OnboardingStep.Guidelines, vm.state.value.step)
        advanceUntilIdle()
        // Not now counts as asked: never asked again automatically.
        assertTrue(container.starter.current().notificationsAsked)
        // Hop's own screen only: Android's dialog can still be offered from the checklist.
        assertFalse(container.starter.current().notificationsPrompted)
        assertTrue(container.starter.current().batteryAsked)
    }

    @Test
    fun permissionStepsAreSkippedOnceAsked() = runTest(dispatcher) {
        container.starter.setNotificationsAsked()
        container.starter.setBatteryAsked()
        val vm = vm(askBoth)
        vm.create()
        advanceUntilIdle()
        assertFalse(vm.state.value.ctx.needsNotifications)
        assertFalse(vm.state.value.ctx.needsBattery)
    }

    @Test
    fun thePhotoIsSavedEvenWhenTheNameIsLeftBlank() = runTest(dispatcher) {
        val vm = vm()
        vm.create()
        advanceUntilIdle()
        val generated = vm.state.value.me!!.generatedName
        vm.setPhoto(jpeg)
        // The preview shows it before anything is saved.
        assertArrayEquals(jpeg, vm.state.value.preview!!.avatarImage)
        vm.saveProfile()
        advanceUntilIdle()
        val me = backend.me()
        assertArrayEquals(jpeg, me.avatarImage)
        assertNull(me.displayName)
        assertEquals(generated, me.name)
        assertEquals(OnboardingStep.FirstFriend, vm.state.value.step)
    }

    @Test
    fun nameAndPhotoAreBothSaved() = runTest(dispatcher) {
        val vm = vm()
        vm.create()
        advanceUntilIdle()
        vm.onName("  Aria  ")
        vm.setPhoto(jpeg)
        vm.saveProfile()
        advanceUntilIdle()
        val me = backend.me()
        assertEquals("Aria", me.displayName)
        assertArrayEquals(jpeg, me.avatarImage)
    }

    @Test
    fun restoringGoesStraightToPermissions() = runTest(dispatcher) {
        // Words from another phone's identity.
        val other = FakeBackend({ now }, dispatcher = dispatcher)
        other.createIdentity(social.hop.data.model.NodeConfig())
        val words = other.exportMnemonic()
        // This phone already agreed (ConsentGatingTest covers the asking).
        prefs.setConsent(social.hop.ui.onboarding.Consent.VERSION, now)
        val vm = vm(askBoth)
        vm.openRestore()
        advanceUntilIdle()
        assertEquals(OnboardingStep.Restore, vm.state.value.step)
        assertTrue(vm.back())
        assertEquals(OnboardingStep.Welcome, vm.state.value.step)
        vm.openRestore()
        advanceUntilIdle()
        vm.onWords(words)
        vm.restore()
        advanceUntilIdle()
        assertEquals(OnboardingStep.Notifications, vm.state.value.step)
        assertTrue(vm.state.value.ctx.restored)
        vm.skipPermission()
        vm.skipPermission()
        advanceUntilIdle()
        assertTrue(vm.state.value.done)
    }

    @Test
    fun backFromAFriendModeReturnsToTheChoices() = runTest(dispatcher) {
        val vm = vm()
        vm.create()
        advanceUntilIdle()
        vm.saveProfile()
        advanceUntilIdle()
        vm.setFriendMode(FriendMode.ShowCode)
        assertTrue(vm.back())
        assertEquals(FriendMode.Choose, vm.state.value.friendMode)
        assertEquals(OnboardingStep.FirstFriend, vm.state.value.step)
        assertTrue(vm.back())
        assertEquals(OnboardingStep.Profile, vm.state.value.step)
        assertFalse(vm.back())
    }
}
