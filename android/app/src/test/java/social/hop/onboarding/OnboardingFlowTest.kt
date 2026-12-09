package social.hop.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import social.hop.ui.onboarding.FlowContext
import social.hop.ui.onboarding.OnboardingFlow
import social.hop.ui.onboarding.OnboardingStep
import social.hop.ui.onboarding.OnboardingStep.Battery
import social.hop.ui.onboarding.OnboardingStep.FirstFriend
import social.hop.ui.onboarding.OnboardingStep.FriendMade
import social.hop.ui.onboarding.OnboardingStep.Guidelines
import social.hop.ui.onboarding.OnboardingStep.Notifications
import social.hop.ui.onboarding.OnboardingStep.Profile
import social.hop.ui.onboarding.OnboardingStep.Restore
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

    @Test
    fun withoutAnInviteTheFriendStepOffersOptions() {
        val ctx = FlowContext(needsNotifications = true, needsBattery = true)
        assertEquals(listOf(Profile, FirstFriend, Notifications, Battery, Guidelines), walk(ctx))
    }

    @Test
    fun anInviteTurnsTheFriendStepIntoTheCelebration() {
        val ctx = FlowContext(hasInvite = true, needsNotifications = true, needsBattery = true)
        assertEquals(listOf(Profile, FriendMade, Notifications, Battery, Guidelines), walk(ctx))
    }

    @Test
    fun permissionsAlreadyGrantedOrAskedAreLeftOut() {
        assertEquals(listOf(Profile, FirstFriend, Guidelines), walk(FlowContext()))
        assertEquals(listOf(Profile, FirstFriend, Battery, Guidelines), walk(FlowContext(needsBattery = true)))
        assertEquals(listOf(Profile, FirstFriend, Notifications, Guidelines), walk(FlowContext(needsNotifications = true)))
    }

    @Test
    fun skippingTheFriendStepGoesStraightOn() {
        // Skip = next() from FirstFriend without a friend made.
        val ctx = FlowContext(needsNotifications = true)
        assertEquals(Notifications, OnboardingFlow.next(FirstFriend, ctx))
        assertEquals(Guidelines, OnboardingFlow.next(FirstFriend, FlowContext()))
    }

    @Test
    fun aFriendMadeOnTheFriendStepContinuesFromTheSameSlot() {
        // Accepting a pasted or scanned invite (or someone accepting mine) mid-step.
        val made = FlowContext(friendMade = true, needsBattery = true)
        assertEquals(Battery, OnboardingFlow.next(FriendMade, made))
        assertEquals(Battery, OnboardingFlow.next(FirstFriend, made))
    }

    @Test
    fun theLastStepEndsOnboarding() {
        assertNull(OnboardingFlow.next(Guidelines, FlowContext()))
    }

    @Test
    fun restoringSkipsProfileFriendAndGuidelines() {
        val ctx = FlowContext(restored = true, needsNotifications = true, needsBattery = true)
        assertEquals(listOf(Restore, Notifications, Battery), OnboardingFlow.steps(ctx))
        assertEquals(Notifications, OnboardingFlow.next(Restore, ctx))
        assertNull(OnboardingFlow.next(Battery, ctx))
        // Restored with nothing to ask: done right away.
        assertNull(OnboardingFlow.next(Restore, FlowContext(restored = true)))
    }

    @Test
    fun restoringWithAnInviteStillCelebratesTheFriend() {
        val ctx = FlowContext(restored = true, hasInvite = true)
        assertEquals(FriendMade, OnboardingFlow.next(Restore, ctx))
        assertNull(OnboardingFlow.next(FriendMade, ctx))
    }

    @Test
    fun backGoesToThePreviousStepButNeverUndoesTheIdentityOrAFriend() {
        val ctx = FlowContext(needsNotifications = true, needsBattery = true)
        assertEquals(Welcome, OnboardingFlow.back(Restore, ctx))
        assertNull(OnboardingFlow.back(Welcome, ctx))
        assertNull(OnboardingFlow.back(Profile, ctx))
        assertEquals(Profile, OnboardingFlow.back(FirstFriend, ctx))
        assertEquals(FirstFriend, OnboardingFlow.back(Notifications, ctx))
        assertEquals(Notifications, OnboardingFlow.back(Battery, ctx))
        assertEquals(Battery, OnboardingFlow.back(Guidelines, ctx))
        val made = ctx.copy(friendMade = true)
        assertNull(OnboardingFlow.back(Notifications, made))
        assertNull(OnboardingFlow.back(Notifications, FlowContext(restored = true, needsNotifications = true)))
    }

    @Test
    fun progressDotsCountTheStepsAfterWelcome() {
        val ctx = FlowContext(needsNotifications = true, needsBattery = true)
        assertNull(OnboardingFlow.progress(Welcome, ctx))
        assertNull(OnboardingFlow.progress(Restore, ctx))
        assertEquals(0 to 5, OnboardingFlow.progress(Profile, ctx))
        assertEquals(1 to 5, OnboardingFlow.progress(FirstFriend, ctx))
        assertEquals(4 to 5, OnboardingFlow.progress(Guidelines, ctx))
        // Same slot, same dot, before and after the friend is made.
        assertEquals(1 to 5, OnboardingFlow.progress(FriendMade, ctx.copy(friendMade = true)))
        assertEquals(1 to 3, OnboardingFlow.progress(FriendMade, FlowContext(hasInvite = true)))
    }
}
