package social.hop.ui.onboarding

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

/**
 * The first run, aimed at "first friend within a minute":
 *
 *     Welcome → Theme tour → Theme → Consent → Profile → First friend (or Friend made)
 *             → Notifications → Battery → Jam → Guidelines → Home
 *
 * - The theme comes first, before any account exists, so every later step wears it.
 * - Consent comes before any account exists, for new accounts and restores alike, and only
 *   while this phone hasn't agreed to the current [Consent.VERSION].
 * - The key is made on the way into Profile.
 * - Opened from an invite: the invite is accepted on its own and the friend step is
 *   "You and Aria are now friends".
 * - Restoring from backup words: Restore instead of Profile, no friend step (unless there's
 *   an invite), and no introductions (Jam, guidelines): they've used Hop before.
 * - A permission step appears only while that permission is still needed and was never
 *   asked for on this phone.
 */
enum class OnboardingStep { Welcome, ThemeTour, ThemePick, Consent, Restore, Profile, FirstFriend, FriendMade, Notifications, Battery, Jam, Guidelines }

/** What decides which steps a run shows. */
data class FlowContext(
    /** "I have backup words" was chosen on Welcome. */
    val restoring: Boolean = false,
    /** This phone hasn't agreed to the current [Consent.VERSION]. */
    val needsConsent: Boolean = false,
    /** An invite arrived by link, share or paste-on-launch before the friend step. */
    val hasInvite: Boolean = false,
    /** A friend was made (invite accepted, or someone accepted mine) during this run. */
    val friendMade: Boolean = false,
    val needsNotifications: Boolean = false,
    val needsBattery: Boolean = false,
    /** Continue in Jam can't see what other apps play yet (no notification access). */
    val needsJam: Boolean = false,
)

object OnboardingFlow {
    /** The steps after Welcome, in order. */
    fun steps(ctx: FlowContext): List<OnboardingStep> = buildList {
        add(ThemeTour)
        add(ThemePick)
        if (ctx.needsConsent) add(Consent)
        add(if (ctx.restoring) Restore else Profile)
        val friend = if (ctx.friendMade || ctx.hasInvite) FriendMade else FirstFriend
        // A restored account already has its friends; only an invite brings a friend step.
        if (!ctx.restoring || ctx.hasInvite || ctx.friendMade) add(friend)
        if (ctx.needsNotifications) add(Notifications)
        if (ctx.needsBattery) add(Battery)
        if (!ctx.restoring && ctx.needsJam) add(Jam)
        if (!ctx.restoring) add(Guidelines)
    }

    /** The step after [step]; null when onboarding is done. */
    fun next(step: OnboardingStep, ctx: FlowContext): OnboardingStep? {
        val seq = steps(ctx)
        if (step == Welcome) return seq.first()
        val i = seq.indexOf(normalize(step, seq))
        return if (i < 0) null else seq.getOrNull(i + 1)
    }

    /**
     * Where Back goes; null when Back should leave the app (or stay put). Before an identity
     * exists Back walks back to Welcome. After, it never undoes the identity, and a friend
     * once made is never un-made.
     */
    fun back(step: OnboardingStep, ctx: FlowContext): OnboardingStep? {
        if (step == Welcome || step == Profile) return null
        val seq = steps(ctx)
        val i = seq.indexOf(normalize(step, seq))
        if (i < 0) return null
        if (i == 0) return Welcome
        return when (val prev = seq[i - 1]) {
            FriendMade, Restore -> null
            else -> prev
        }
    }

    /**
     * Progress for the dots: (index, count), or null on steps without dots. Consent is a gate,
     * not a step, so it has none; the tour and the theme pick share one dot, as do the two
     * faces of the friend step.
     */
    fun progress(step: OnboardingStep, ctx: FlowContext): Pair<Int, Int>? {
        if (step == Welcome || step == Consent) return null
        val slots = steps(ctx).filter { it != Consent }.map(::slot).distinct()
        val i = slots.indexOf(slot(step))
        return if (i < 0) null else i to slots.size
    }

    private fun slot(step: OnboardingStep): OnboardingStep = when (step) {
        ThemePick -> ThemeTour
        FriendMade -> FirstFriend
        else -> step
    }

    /** FirstFriend and FriendMade occupy the same slot. */
    private fun normalize(step: OnboardingStep, seq: List<OnboardingStep>): OnboardingStep = when {
        step == FirstFriend && FirstFriend !in seq && FriendMade in seq -> FriendMade
        step == FriendMade && FriendMade !in seq && FirstFriend in seq -> FirstFriend
        else -> step
    }
}
