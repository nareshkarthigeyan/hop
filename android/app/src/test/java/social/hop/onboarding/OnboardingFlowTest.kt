package social.hop.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import social.hop.ui.onboarding.FlowContext
import social.hop.ui.onboarding.OnboardingFlow
import social.hop.ui.onboarding.OnboardingStep
import social.hop.ui.onboarding.OnboardingStep.Battery
import social.hop.ui.onboarding.OnboardingStep.Consent
import social.hop.ui.onboarding.OnboardingStep.FirstFriend
import social.hop.ui.onboarding.OnboardingStep.FriendMade
import social.hop.ui.onboarding.OnboardingStep.Guidelines
import social.hop.ui.onboarding.OnboardingStep.Jam
import social.hop.ui.onboarding.OnboardingStep.Notifications
import social.hop.ui.onboarding.OnboardingStep.Profile
import social.hop.ui.onboarding.OnboardingStep.Restore
import social.hop.ui.onboarding.OnboardingStep.ThemePick
import social.hop.ui.onboarding.OnboardingStep.ThemeTour
import social.hop.ui.onboarding.OnboardingStep.Welcome

class OnboardingFlowTest {

    /** Walks [OnboardingFlow.next] from Welcome to the end. */
    private fun walk(ctx: FlowContext, from: OnboardingStep = Welcome): List<OnboardingStep> {
        val out = mutableListOf<OnboardingStep>()
        var s: OnboardingStep? = OnboardingFlow.next(from, ctx)
        while (s != null) {
            out += s
            s = OnboardingFlow.next(s, ctx)
            check(out.size < 20) { "loop" }
        }
        return out
    }

    /** A new phone with nothing granted yet. */
    private val fresh = FlowContext(needsConsent = true, needsNotifications = true, needsBattery = true, needsJam = true)

    @Test
    fun aNewAccountPicksAThemeFirstThenAgreesThenMakesItsProfile() {
        assertEquals(
            listOf(ThemeTour, ThemePick, Consent, Profile, FirstFriend, Notifications, Battery, Jam, Guidelines),
            walk(fresh),
        )
    }

    @Test
    fun aPhoneThatAlreadyAgreedSkipsConsent() {
        assertEquals(listOf(ThemeTour, ThemePick, Profile, FirstFriend, Guidelines), walk(FlowContext()))
    }

    @Test
    fun anInviteTurnsTheFriendStepIntoTheCelebration() {
        assertEquals(
            listOf(ThemeTour, ThemePick, Consent, Profile, FriendMade, Notifications, Battery, Jam, Guidelines),
            walk(fresh.copy(hasInvite = true)),
        )
    }

    @Test
    fun permissionsAlreadyGrantedOrAskedAreLeftOut() {
        assertEquals(listOf(ThemeTour, ThemePick, Profile, FirstFriend, Battery, Guidelines), walk(FlowContext(needsBattery = true)))
        assertEquals(listOf(ThemeTour, ThemePick, Profile, FirstFriend, Notifications, Guidelines), walk(FlowContext(needsNotifications = true)))
        assertEquals(listOf(ThemeTour, ThemePick, Profile, FirstFriend, Jam, Guidelines), walk(FlowContext(needsJam = true)))
    }

    @Test
    fun theJamStepComesAfterThePermissionsAndBeforeTheGuidelines() {
        assertEquals(Jam, OnboardingFlow.next(Battery, fresh))
        assertEquals(Guidelines, OnboardingFlow.next(Jam, fresh))
    }

    @Test
    fun skippingTheFriendStepGoesStraightOn() {
        assertEquals(Notifications, OnboardingFlow.next(FirstFriend, FlowContext(needsNotifications = true)))
        assertEquals(Guidelines, OnboardingFlow.next(FirstFriend, FlowContext()))
    }

    @Test
    fun aFriendMadeOnTheFriendStepContinuesFromTheSameSlot() {
        val made = FlowContext(friendMade = true, needsBattery = true)
        assertEquals(Battery, OnboardingFlow.next(FriendMade, made))
        assertEquals(Battery, OnboardingFlow.next(FirstFriend, made))
    }

    @Test
    fun theLastStepEndsOnboarding() {
        assertNull(OnboardingFlow.next(Guidelines, FlowContext()))
    }

    @Test
    fun restoringPicksAThemeThenSkipsProfileFriendAndIntroductions() {
        val ctx = fresh.copy(restoring = true)
        assertEquals(listOf(ThemeTour, ThemePick, Consent, Restore, Notifications, Battery), walk(ctx))
        // Already agreed on this phone: straight from the theme to the words.
        assertEquals(Restore, OnboardingFlow.next(ThemePick, ctx.copy(needsConsent = false)))
        // Restored with nothing to ask: done right away.
        assertNull(OnboardingFlow.next(Restore, FlowContext(restoring = true)))
    }

    @Test
    fun restoringWithAnInviteStillCelebratesTheFriend() {
        val ctx = FlowContext(restoring = true, hasInvite = true)
        assertEquals(FriendMade, OnboardingFlow.next(Restore, ctx))
        assertNull(OnboardingFlow.next(FriendMade, ctx))
    }

    @Test
    fun beforeTheIdentityBackWalksToWelcome() {
        assertNull(OnboardingFlow.back(Welcome, fresh))
        assertEquals(Welcome, OnboardingFlow.back(ThemeTour, fresh))
        assertEquals(ThemeTour, OnboardingFlow.back(ThemePick, fresh))
        assertEquals(ThemePick, OnboardingFlow.back(Consent, fresh))
        val restoring = fresh.copy(restoring = true)
        assertEquals(Consent, OnboardingFlow.back(Restore, restoring))
        // Once agreed, Back from the words goes to the theme, not to the agreement again.
        assertEquals(ThemePick, OnboardingFlow.back(Restore, restoring.copy(needsConsent = false)))
    }

    @Test
    fun afterTheIdentityBackNeverUndoesItOrAFriend() {
        val ctx = fresh.copy(needsConsent = false)
        assertNull(OnboardingFlow.back(Profile, ctx))
        assertEquals(Profile, OnboardingFlow.back(FirstFriend, ctx))
        assertEquals(FirstFriend, OnboardingFlow.back(Notifications, ctx))
        assertEquals(Notifications, OnboardingFlow.back(Battery, ctx))
        assertEquals(Battery, OnboardingFlow.back(Jam, ctx))
        assertEquals(Jam, OnboardingFlow.back(Guidelines, ctx))
        assertNull(OnboardingFlow.back(Notifications, ctx.copy(friendMade = true)))
        assertNull(OnboardingFlow.back(Notifications, FlowContext(restoring = true, needsNotifications = true)))
    }

    @Test
    fun progressCountsStepsNotTheConsentGate() {
        // Theme, profile, friend, notifications, battery, Jam, guidelines.
        assertNull(OnboardingFlow.progress(Welcome, fresh))
        assertNull(OnboardingFlow.progress(Consent, fresh))
        assertEquals(0 to 7, OnboardingFlow.progress(ThemeTour, fresh))
        // The tour and the pick are one step.
        assertEquals(0 to 7, OnboardingFlow.progress(ThemePick, fresh))
        assertEquals(1 to 7, OnboardingFlow.progress(Profile, fresh))
        assertEquals(5 to 7, OnboardingFlow.progress(Jam, fresh))
        assertEquals(6 to 7, OnboardingFlow.progress(Guidelines, fresh))
        // Agreeing doesn't change the count.
        assertEquals(1 to 7, OnboardingFlow.progress(Profile, fresh.copy(needsConsent = false)))
        // Same slot, same dot, before and after the friend is made.
        assertEquals(2 to 7, OnboardingFlow.progress(FriendMade, fresh.copy(friendMade = true)))
        // Restoring: theme, words, notifications, battery.
        assertEquals(1 to 4, OnboardingFlow.progress(Restore, fresh.copy(restoring = true)))
    }
}
