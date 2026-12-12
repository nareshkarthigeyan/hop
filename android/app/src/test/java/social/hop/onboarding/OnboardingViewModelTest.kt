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
import kotlinx.coroutines.test.TestScope
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import androidx.datastore.preferences.core.mutablePreferencesOf
import social.hop.data.feed.FeedLocalCodec
import social.hop.ui.onboarding.Consent
import social.hop.ui.onboarding.RestrictedSettings
import social.hop.ui.theme.HopPalette
import social.hop.ui.theme.ThemeLook
import social.hop.ui.theme.ThemeMode
import social.hop.ui.onboarding.FriendMode
import social.hop.ui.onboarding.OnboardingFlow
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

    /** What Android says: every permission still needed unless a test says otherwise. */
    private class Probe(
        var notifications: Boolean = true,
        var battery: Boolean = true,
        var jam: Boolean = false,
    ) : PermissionProbe {
        override fun notificationsNeeded() = notifications
        override fun batteryNeeded() = battery
        override fun jamNeeded() = jam
        override fun jamRestricted() = false
    }

    private val askBoth = Probe()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        backend = FakeBackend({ now }, dispatcher = dispatcher)
        // This phone already agreed (ConsentGatingTest covers the asking).
        prefs = MemoryPrefs(AppSettings(consentVersion = Consent.VERSION))
        container = AppContainer(null, backend, prefs, isDemo = true, clock = { now })
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm(probe: PermissionProbe = PermissionProbe.None) = OnboardingViewModel(container, probe)

    /** Get started, then straight through the theme as it is: on Profile, with a key. */
    private fun TestScope.newAccount(vm: OnboardingViewModel) {
        vm.getStarted()
        advanceUntilIdle()
        assertEquals(OnboardingStep.ThemeTour, vm.state.value.step)
        vm.advance() // Choose a theme
        vm.advance() // Continue
        advanceUntilIdle()
        assertEquals(OnboardingStep.Profile, vm.state.value.step)
    }

    @Test
    fun withoutAnInviteCreateThenSkipEverything() = runTest(dispatcher) {
        val vm = vm()
        advanceUntilIdle()
        newAccount(vm)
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
        newAccount(vm)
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
        newAccount(vm)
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
        newAccount(vm)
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
        newAccount(vm)
        assertFalse(vm.state.value.ctx.needsNotifications)
        assertFalse(vm.state.value.ctx.needsBattery)
    }

    @Test
    fun theProgressDotsCountTheSameStepsOnTheTourAsAfterTheKeyIsMade() = runTest(dispatcher) {
        val vm = vm(Probe(jam = true))
        advanceUntilIdle()
        vm.getStarted()
        advanceUntilIdle()
        assertEquals(OnboardingStep.ThemeTour, vm.state.value.step)
        // Theme, profile, friend, notifications, battery, Jam, guidelines.
        assertEquals(0 to 7, OnboardingFlow.progress(vm.state.value.step, vm.state.value.ctx))
        vm.advance()
        vm.advance()
        advanceUntilIdle()
        assertEquals(OnboardingStep.Profile, vm.state.value.step)
        assertEquals(1 to 7, OnboardingFlow.progress(vm.state.value.step, vm.state.value.ctx))
    }

    @Test
    fun thePhotoIsSavedEvenWhenTheNameIsLeftBlank() = runTest(dispatcher) {
        val vm = vm()
        newAccount(vm)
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
        newAccount(vm)
        vm.onName("  Aria  ")
        vm.setPhoto(jpeg)
        vm.saveProfile()
        advanceUntilIdle()
        val me = backend.me()
        assertEquals("Aria", me.displayName)
        assertArrayEquals(jpeg, me.avatarImage)
    }

    @Test
    fun restoringPicksAThemeThenGoesStraightToPermissions() = runTest(dispatcher) {
        // Words from another phone's identity.
        val other = FakeBackend({ now }, dispatcher = dispatcher)
        other.createIdentity(social.hop.data.model.NodeConfig())
        val words = other.exportMnemonic()
        // Notification access off too: a restore still gets no Jam introduction.
        val vm = vm(Probe(jam = true))
        vm.openRestore()
        advanceUntilIdle()
        assertEquals(OnboardingStep.ThemeTour, vm.state.value.step)
        vm.advance()
        vm.pickPalette(HopPalette.Forest)
        vm.advance()
        advanceUntilIdle()
        assertEquals(OnboardingStep.Restore, vm.state.value.step)
        // Back from the words goes to the theme, then the tour, then Welcome.
        assertTrue(vm.back())
        assertEquals(OnboardingStep.ThemePick, vm.state.value.step)
        assertTrue(vm.back())
        assertTrue(vm.back())
        assertEquals(OnboardingStep.Welcome, vm.state.value.step)
        vm.openRestore()
        advanceUntilIdle()
        vm.advance()
        vm.advance()
        advanceUntilIdle()
        vm.onWords(words)
        vm.restore()
        advanceUntilIdle()
        assertEquals(OnboardingStep.Notifications, vm.state.value.step)
        assertTrue(vm.state.value.ctx.restoring)
        vm.skipPermission()
        vm.skipPermission()
        advanceUntilIdle()
        assertTrue(vm.state.value.done)
        assertEquals(HopPalette.Forest, container.feedLocal.state.value.palette)
    }

    @Test
    fun backFromAFriendModeReturnsToTheChoices() = runTest(dispatcher) {
        val vm = vm()
        newAccount(vm)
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

    // ---- Theme ------------------------------------------------------------------------------

    @Test
    fun theTourShowsEachThemeWithoutSavingIt() = runTest(dispatcher) {
        val vm = vm()
        vm.getStarted()
        advanceUntilIdle()
        // The whole app wears the theme on show, in the phone's mode until one is tapped.
        assertEquals(ThemeLook(HopPalette.Hop, ThemeMode.System), container.themePreview.value)
        vm.onTourPage(HopPalette.Blaze.ordinal)
        assertEquals(ThemeLook(HopPalette.Blaze, ThemeMode.System), container.themePreview.value)
        vm.onTourMode(ThemeMode.Dark)
        assertEquals(ThemeLook(HopPalette.Blaze, ThemeMode.Dark), container.themePreview.value)
        // Nothing chosen yet.
        assertEquals(HopPalette.Hop, container.feedLocal.state.value.palette)
        assertEquals(ThemeMode.System, container.feedLocal.state.value.themeMode)
        // Back to Welcome: the app goes back to the saved theme.
        assertTrue(vm.back())
        assertEquals(OnboardingStep.Welcome, vm.state.value.step)
        assertNull(container.themePreview.value)
    }

    @Test
    fun skipGoesToThePickWhichStartsAtHopAndSystemAndBackReplaysTheTour() = runTest(dispatcher) {
        val vm = vm()
        vm.getStarted()
        advanceUntilIdle()
        vm.onTourPage(HopPalette.Vapor.ordinal)
        vm.leaveTour() // Choose a theme, mid-tour
        assertEquals(OnboardingStep.ThemePick, vm.state.value.step)
        // The pick shows (and the app wears) the saved choice, Hop and System on a new phone.
        assertNull(container.themePreview.value)
        assertEquals(HopPalette.Hop, vm.savedTheme.value.palette)
        assertEquals(ThemeMode.System, vm.savedTheme.value.themeMode)
        // The old tour, still on screen under the sliding pick, can't change the chrome.
        vm.onTourPage(HopPalette.Lemon.ordinal)
        assertNull(container.themePreview.value)
        assertTrue(vm.back())
        assertEquals(OnboardingStep.ThemeTour, vm.state.value.step)
        assertEquals(0, vm.state.value.tourPage)
        assertEquals(HopPalette.Hop, container.themePreview.value?.palette)
    }

    @Test
    fun choosingOrTheTourEndingGoesToThePickOnce() = runTest(dispatcher) {
        val vm = vm()
        vm.getStarted()
        advanceUntilIdle()
        vm.leaveTour()
        assertEquals(OnboardingStep.ThemePick, vm.state.value.step)
        // A tour already left (a second tap on Choose a theme, or it ran out under the sliding pick) doesn't skip the pick.
        vm.leaveTour()
        assertEquals(OnboardingStep.ThemePick, vm.state.value.step)
    }

    @Test
    fun lightOrDarkFromTheTourCarriesIntoThePick() = runTest(dispatcher) {
        val vm = vm()
        vm.getStarted()
        advanceUntilIdle()
        vm.onTourMode(ThemeMode.Dark)
        vm.leaveTour()
        assertEquals(OnboardingStep.ThemePick, vm.state.value.step)
        assertEquals(ThemeMode.Dark, vm.savedTheme.value.themeMode)
        assertEquals(HopPalette.Hop, vm.savedTheme.value.palette)
    }

    @Test
    fun theThemePickedIsSavedWhereAppearanceReadsItAndSurvivesARestart() = runTest(dispatcher) {
        val vm = vm()
        vm.getStarted()
        advanceUntilIdle()
        repeat(HopPalette.entries.size) { vm.onTourPage(it) } // swiped through them all
        vm.advance()
        vm.pickPalette(HopPalette.Blaze)
        vm.pickMode(ThemeMode.Dark)
        vm.advance()
        advanceUntilIdle()
        assertEquals(OnboardingStep.Profile, vm.state.value.step)
        vm.saveProfile()
        advanceUntilIdle()
        vm.advance() // Skip the friend
        vm.advance() // Guidelines
        advanceUntilIdle()
        assertTrue(vm.state.value.done)
        assertNull(container.themePreview.value)
        val saved = container.feedLocal.state.value
        assertEquals(HopPalette.Blaze, saved.palette)
        assertEquals(ThemeMode.Dark, saved.themeMode)
        // What's written to disk reads back the same after a restart.
        val disk = mutablePreferencesOf()
        FeedLocalCodec.encode(disk, saved)
        val back = FeedLocalCodec.decode(disk)
        assertEquals(HopPalette.Blaze, back.palette)
        assertEquals(ThemeMode.Dark, back.themeMode)
    }

    // ---- Jam --------------------------------------------------------------------------------

    @Test
    fun theJamStepTurnsContinueInJamOnAndMovesOnOnceAccessIsGranted() = runTest(dispatcher) {
        prefs.setJamContinue(false)
        val probe = Probe(notifications = false, battery = false, jam = true)
        val vm = vm(probe)
        newAccount(vm)
        assertTrue(vm.state.value.ctx.needsJam)
        vm.saveProfile()
        advanceUntilIdle()
        vm.advance() // Skip the friend
        assertEquals(OnboardingStep.Jam, vm.state.value.step)
        vm.turnOnJam()
        advanceUntilIdle()
        assertTrue(prefs.current().jamContinue)
        // Back from Android's page without turning it on: still here.
        vm.jamChecked()
        assertEquals(OnboardingStep.Jam, vm.state.value.step)
        probe.jam = false
        vm.jamChecked()
        assertEquals(OnboardingStep.Guidelines, vm.state.value.step)
    }

    @Test
    fun notNowOnTheJamStepGoesOn() = runTest(dispatcher) {
        val vm = vm(Probe(notifications = false, battery = false, jam = true))
        newAccount(vm)
        vm.saveProfile()
        advanceUntilIdle()
        vm.advance()
        assertEquals(OnboardingStep.Jam, vm.state.value.step)
        vm.skipPermission()
        assertEquals(OnboardingStep.Guidelines, vm.state.value.step)
    }

    @Test
    fun restrictedSettingsNoteIsForAndroid13InstallsOutsideThePlayStore() {
        assertFalse(RestrictedSettings.likely(32, null))
        assertTrue(RestrictedSettings.likely(33, null))
        assertTrue(RestrictedSettings.likely(35, "com.google.android.packageinstaller"))
        assertTrue(RestrictedSettings.likely(35, "org.fdroid.fdroid"))
        assertFalse(RestrictedSettings.likely(35, "com.android.vending"))
    }
}
