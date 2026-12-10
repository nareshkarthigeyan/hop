package social.hop.ui.onboarding

/**
 * The first run, aimed at "first friend within a minute":
 *
 *     Welcome → Consent → Profile → First friend (or Friend made) → Notifications → Battery → Guidelines → Home
 *
 * - Consent comes before any account exists, for new accounts and restores alike, and only
 *   while this phone hasn't agreed to the current [Consent.VERSION].
 *
 * - Opened from an invite: the invite is accepted on its own and the friend step is
 *   "You and Aria are now friends".
 * - Restoring from backup words: no profile or friend step (unless there's an invite),
 *   and no guidelines (they've used Hop before).
 * - A permission step appears only while that permission is still needed and was never
 *   asked for on this phone.
 */
enum class OnboardingStep { Welcome, Consent, Restore, Profile, FirstFriend, FriendMade, Notifications, Battery, Guidelines }

/** What decides which steps a run shows. */
data class FlowContext(
    /** An invite arrived by link, share or paste-on-launch before the friend step. */
    val hasInvite: Boolean = false,
    /** The identity came from backup words. */
    val restored: Boolean = false,
    /** A friend was made (invite accepted, or someone accepted mine) during this run. */
    val friendMade: Boolean = false,
    val needsNotifications: Boolean = false,
    val needsBattery: Boolean = false,
)

object OnboardingFlow {
    /** The steps after Welcome, in order: also what the progress dots count. */
    fun steps(ctx: FlowContext): List<OnboardingStep> = buildList {
        add(if (ctx.restored) OnboardingStep.Restore else OnboardingStep.Profile)
        val friend = if (ctx.friendMade || ctx.hasInvite) OnboardingStep.FriendMade else OnboardingStep.FirstFriend
        // A restored account already has its friends; only an invite brings a friend step.
        if (!ctx.restored || ctx.hasInvite || ctx.friendMade) add(friend)
        if (ctx.needsNotifications) add(OnboardingStep.Notifications)
        if (ctx.needsBattery) add(OnboardingStep.Battery)
        if (!ctx.restored) add(OnboardingStep.Guidelines)
    }

    /** The step after [step]; null when onboarding is done. */
    fun next(step: OnboardingStep, ctx: FlowContext): OnboardingStep? {
        val seq = steps(ctx)
        if (step == OnboardingStep.Welcome) return seq.first()
        val i = seq.indexOf(normalize(step, seq))
        return if (i < 0) null else seq.getOrNull(i + 1)
    }

    /** Where Back goes; null when Back should leave the app (or stay put). */
    fun back(step: OnboardingStep, ctx: FlowContext): OnboardingStep? {
        // Before an identity exists, Consent and Restore go back to Welcome. After, there's no undoing it.
        if (step == OnboardingStep.Restore || step == OnboardingStep.Consent) return OnboardingStep.Welcome
        if (step == OnboardingStep.Welcome || step == OnboardingStep.Profile) return null
        val seq = steps(ctx)
        val i = seq.indexOf(normalize(step, seq))
        if (i <= 0) return null
        val prev = seq[i - 1]
        // A celebrated friend is never "un-made", and Restore can't be repeated.
        return when (prev) {
            OnboardingStep.FriendMade, OnboardingStep.Restore -> null
            else -> prev
        }
    }

    /** Progress for the dots: (index, count), or null on steps without dots. */
    fun progress(step: OnboardingStep, ctx: FlowContext): Pair<Int, Int>? {
        if (step == OnboardingStep.Welcome || step == OnboardingStep.Consent || step == OnboardingStep.Restore) return null
        val seq = steps(ctx).filter { it != OnboardingStep.Restore }
        val i = seq.indexOf(normalize(step, seq))
        return if (i < 0) null else i to seq.size
    }

    /** FirstFriend and FriendMade occupy the same slot. */
    private fun normalize(step: OnboardingStep, seq: List<OnboardingStep>): OnboardingStep = when {
        step == OnboardingStep.FirstFriend && OnboardingStep.FirstFriend !in seq && OnboardingStep.FriendMade in seq -> OnboardingStep.FriendMade
        step == OnboardingStep.FriendMade && OnboardingStep.FriendMade !in seq && OnboardingStep.FirstFriend in seq -> OnboardingStep.FirstFriend
        else -> step
    }
}
