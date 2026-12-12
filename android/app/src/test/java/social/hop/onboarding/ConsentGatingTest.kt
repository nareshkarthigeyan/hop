package social.hop.onboarding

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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.ui.onboarding.Consent
import social.hop.ui.onboarding.FlowContext
import social.hop.ui.onboarding.OnboardingFlow
import social.hop.ui.onboarding.OnboardingStep
import social.hop.ui.onboarding.OnboardingViewModel

/** Nobody gets into Hop without agreeing, and a new version asks again once. */
@OptIn(ExperimentalCoroutinesApi::class)
class ConsentGatingTest {
    private val dispatcher = StandardTestDispatcher()
    private val now = 1_765_190_000_000L
    private lateinit var prefs: MemoryPrefs
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        prefs = MemoryPrefs()
        container = AppContainer(null, FakeBackend({ now }, dispatcher = dispatcher), prefs, isDemo = true, clock = { now })
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun versionRules() {
        assertTrue(Consent.needed(0))
        assertFalse(Consent.needed(Consent.VERSION))
        assertTrue(Consent.needed(Consent.VERSION - 1))
        assertFalse(Consent.needed(Consent.VERSION + 1))
    }

    @Test
    fun agreeNeedsEveryPointTicked() {
        val all = Consent.POINTS.map { it.tag }.toSet()
        assertEquals(5, all.size)
        assertTrue(Consent.canAgree(all))
        assertFalse(Consent.canAgree(emptySet()))
        // Deleting and losing your words are the ones that matter most: each needs its own tick.
        assertFalse(Consent.canAgree(all - "consent-deleting"))
        assertFalse(Consent.canAgree(all - "consent-words"))
    }

    @Test
    fun existingUsersSeeItOnceAsAnInterstitial() {
        assertFalse("not during onboarding", Consent.interstitial(AppSettings(onboardingDone = false, consentVersion = 0)))
        assertTrue("onboarded before consent existed", Consent.interstitial(AppSettings(onboardingDone = true, consentVersion = 0)))
        assertFalse("already agreed", Consent.interstitial(AppSettings(onboardingDone = true, consentVersion = Consent.VERSION)))
        assertTrue("an older version", Consent.interstitial(AppSettings(onboardingDone = true, consentVersion = Consent.VERSION - 1)))
    }

    /** Get started (or I have backup words), then straight through the theme as it is. */
    private fun kotlinx.coroutines.test.TestScope.throughTheTheme(vm: OnboardingViewModel, restore: Boolean = false) {
        if (restore) vm.openRestore() else vm.getStarted()
        advanceUntilIdle()
        assertEquals(OnboardingStep.ThemeTour, vm.state.value.step)
        vm.advance() // Choose a theme
        assertEquals(OnboardingStep.ThemePick, vm.state.value.step)
        vm.advance() // Continue
        advanceUntilIdle()
    }

    @Test
    fun getStartedAsksFirstThenCreatesTheAccount() = runTest(dispatcher) {
        val vm = OnboardingViewModel(container)
        advanceUntilIdle()
        throughTheTheme(vm)
        assertEquals(OnboardingStep.Consent, vm.state.value.step)
        assertNull("no account before agreeing", vm.state.value.me)
        assertNull(OnboardingFlow.progress(OnboardingStep.Consent, vm.state.value.ctx))
        vm.agree()
        advanceUntilIdle()
        assertEquals(Consent.VERSION, prefs.current().consentVersion)
        assertEquals(now, prefs.current().consentAt)
        assertEquals(OnboardingStep.Profile, vm.state.value.step)
        assertNotNull("the key is made on the way into Profile", vm.state.value.me)
    }

    @Test
    fun restoringAsksFirstToo() = runTest(dispatcher) {
        val vm = OnboardingViewModel(container)
        advanceUntilIdle()
        throughTheTheme(vm, restore = true)
        assertEquals(OnboardingStep.Consent, vm.state.value.step)
        vm.agree()
        advanceUntilIdle()
        assertEquals(OnboardingStep.Restore, vm.state.value.step)
        assertEquals(Consent.VERSION, prefs.current().consentVersion)
    }

    @Test
    fun backFromConsentWalksBackToWelcomeWithoutAgreeing() = runTest(dispatcher) {
        val vm = OnboardingViewModel(container)
        advanceUntilIdle()
        throughTheTheme(vm)
        assertTrue(vm.back())
        assertEquals(OnboardingStep.ThemePick, vm.state.value.step)
        assertTrue(vm.back())
        assertEquals(OnboardingStep.ThemeTour, vm.state.value.step)
        assertTrue(vm.back())
        assertEquals(OnboardingStep.Welcome, vm.state.value.step)
        assertFalse(vm.back())
        assertEquals(0, prefs.current().consentVersion)
        assertNull(vm.state.value.me)
        assertEquals(OnboardingStep.ThemePick, OnboardingFlow.back(OnboardingStep.Consent, FlowContext(needsConsent = true)))
    }

    @Test
    fun alreadyAgreedSkipsStraightToTheAccount() = runTest(dispatcher) {
        prefs.setConsent(Consent.VERSION, now - 1000)
        val vm = OnboardingViewModel(container)
        advanceUntilIdle()
        throughTheTheme(vm)
        assertEquals(OnboardingStep.Profile, vm.state.value.step)
        assertEquals(now - 1000, prefs.current().consentAt)
    }
}
