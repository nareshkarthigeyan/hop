package social.hop.screenshots

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.navigation.compose.rememberNavController
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.data.fake.FakeIds
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.Navigator
import social.hop.ui.call.CallEndedFigure
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopTopBar
import social.hop.ui.invite.InviteScreen
import social.hop.ui.mascot.MascotEmptyState
import social.hop.ui.mascot.MascotPose
import social.hop.ui.onboarding.FlowContext
import social.hop.ui.onboarding.OnboardingContent
import social.hop.ui.onboarding.OnboardingState
import social.hop.ui.onboarding.OnboardingStep
import social.hop.ui.onboarding.OnboardingViewModel
import social.hop.ui.onboarding.PermissionProbe
import social.hop.ui.onboarding.TourPlay
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import social.hop.ui.theme.HopPalette
import social.hop.ui.theme.ThemeLook
import social.hop.ui.theme.ThemeMode

/** Every onboarding step and the mascot empty states in the free screens, light and dark, with made-up people. */
class OnboardingShots : ScreenshotTest() {

    private val now = 1_765_400_000_000L

    private fun person(name: String, me: Boolean = false): Profile {
        val key = FakeIds.sha256("shots:$name")
        val generated = FakeIds.generatedName(key)
        return Profile(
            feed = FakeIds.feedId(key), handle = FakeIds.handle(generated, key), generatedName = generated,
            displayName = name, bio = null, avatarSeed = FakeIds.avatarSeed(key), hop = if (me) 0 else 1,
            followingCount = 0, followersCount = 0, postsCount = 0, isMe = me, iFollow = !me, followsMe = !me, blocked = false,
        )
    }

    private val me = person("Ana", me = true)
    private val friend = person("Bo")
    private val everyStep = FlowContext(needsNotifications = true, needsBattery = true, needsJam = true)

    @Composable
    private fun WithApp(onboarded: Boolean = false, theme: ThemeLook? = null, content: @Composable (AppContainer) -> Unit) {
        val container = remember {
            AppContainer(null, FakeBackend({ now }, startOnboarded = onboarded), MemoryPrefs(), isDemo = true, clock = { now }).also { c ->
                theme?.let { c.feedLocal.setPalette(it.palette); c.feedLocal.setThemeMode(it.mode) }
            }
        }
        val nav = Navigator(rememberNavController())
        CompositionLocalProvider(LocalAppContainer provides container, LocalNavigator provides nav) { content(container) }
    }

    private fun step(name: String, state: OnboardingState, probe: PermissionProbe = PermissionProbe.None) = shots("onboarding-$name") {
        WithApp { container ->
            val vm = remember { OnboardingViewModel(container, probe).also { it.showForTest(state) } }
            OnboardingContent(vm)
        }
    }

    @Test fun welcome() = step("1-welcome", OnboardingState(OnboardingStep.Welcome, ctx = everyStep))

    /**
     * The tour mid-wipe: the next theme halfway across the one on show, which the chrome still
     * wears. Light and dark; Terminal into Game Boy (dark only into light only); and a small
     * phone at 1.3x text.
     */
    @Test
    fun themeTour() {
        val count = HopPalette.entries.size
        val half = TourPlay.STEP_MS / 2
        data class Case(val name: String, val shown: HopPalette, val mode: ThemeMode, val small: Boolean = false, val paused: Boolean = false)
        for (f in listOf(
            Case("wipe-light", HopPalette.Hop, ThemeMode.Light),
            Case("wipe-dark", HopPalette.Hop, ThemeMode.Dark),
            Case("wipe-terminal-gameboy", HopPalette.Terminal, ThemeMode.Light),
            Case("wipe-vapor-lemon", HopPalette.Vapor, ThemeMode.Light, paused = true),
            Case("wipe-small-large-text", HopPalette.Forest, ThemeMode.Dark, small = true),
        )) {
            val dark = f.shown.isDark(f.mode == ThemeMode.Dark)
            val state = OnboardingState(OnboardingStep.ThemeTour, ctx = everyStep, tourPage = f.shown.ordinal, tourMode = f.mode)
            val tour = TourPlay(count, shown = f.shown.ordinal, elapsed = half, paused = f.paused)
            val frame = if (f.small) Frame.Screen(360, 640) else Frame.Phone
            shot("onboarding-2-tour-${f.name}", dark = dark, palette = f.shown, frame = frame) {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, if (f.small) 1.3f else 1f)) {
                    WithApp { container ->
                        val vm = remember { OnboardingViewModel(container).also { it.showForTest(state, tour) } }
                        OnboardingContent(vm)
                    }
                }
            }
        }
    }

    /** Reduced motion or a screen reader: the manual pager, on a theme with both modes. */
    @Test
    fun themeTourManual() {
        val state = OnboardingState(OnboardingStep.ThemeTour, ctx = everyStep, tourPage = HopPalette.Ocean.ordinal, tourMode = ThemeMode.Dark)
        shot("onboarding-2-tour-manual-ocean-dark", dark = true, palette = HopPalette.Ocean) {
            WithApp { container ->
                val vm = remember { OnboardingViewModel(container).also { it.showForTest(state) } }
                OnboardingContent(vm)
            }
        }
    }

    /** The pick with nothing changed (Hop, System), and with Blaze, which only comes in dark. */
    @Test
    fun themePick() {
        val state = OnboardingState(OnboardingStep.ThemePick, ctx = everyStep)
        for ((name, look, dark) in listOf(
            Triple("light", ThemeLook(HopPalette.Hop, ThemeMode.Light), false),
            Triple("dark", ThemeLook(HopPalette.Hop, ThemeMode.Dark), true),
            Triple("blaze", ThemeLook(HopPalette.Blaze, ThemeMode.Dark), true),
        )) {
            shot("onboarding-3-pick-$name", dark = dark, palette = look.palette) {
                WithApp(theme = look) { container ->
                    val vm = remember { OnboardingViewModel(container).also { it.showForTest(state) } }
                    OnboardingContent(vm)
                }
            }
        }
    }

    @Test fun makingKey() = step("3-making-key", OnboardingState(OnboardingStep.Profile, ctx = everyStep, busy = true))

    @Test fun profile() = step("3-profile", OnboardingState(OnboardingStep.Profile, ctx = everyStep, me = me, name = "Ana"))

    @Test fun firstFriend() = step("4-first-friend", OnboardingState(OnboardingStep.FirstFriend, ctx = everyStep, me = me))

    @Test fun friendMade() = step("5-friend-made", OnboardingState(OnboardingStep.FriendMade, ctx = everyStep.copy(friendMade = true), me = me, friend = friend))

    @Test fun notifications() = step("6-notifications", OnboardingState(OnboardingStep.Notifications, ctx = everyStep, me = me))

    @Test fun battery() = step("7-battery", OnboardingState(OnboardingStep.Battery, ctx = everyStep, me = me))

    /** Notification access still off, as on any phone that sees the Jam step. */
    private fun jamProbe(restricted: Boolean) = object : PermissionProbe {
        override fun notificationsNeeded() = false
        override fun batteryNeeded() = false
        override fun jamNeeded() = true
        override fun jamRestricted() = restricted
    }

    @Test fun jam() = step("7b-jam", OnboardingState(OnboardingStep.Jam, ctx = everyStep, me = me), jamProbe(restricted = false))

    /** Android 13+, installed from an APK file: the way round "restricted setting". */
    @Test fun jamRestricted() = step("7c-jam-restricted", OnboardingState(OnboardingStep.Jam, ctx = everyStep, me = me), jamProbe(restricted = true))

    @Test fun done() = step("8-done", OnboardingState(OnboardingStep.Guidelines, ctx = everyStep, me = me))

    @Test fun restore() = step("0-restore", OnboardingState(OnboardingStep.Restore, ctx = FlowContext(restoring = true)))

    @Test
    fun notificationsEmpty() = shots("empty-notifications") {
        Column {
            HopTopBar("Notifications")
            MascotEmptyState(MascotPose.Sleeping, "No notifications yet", "Likes, replies and friend requests arrive here as your friends' phones sync with yours.")
        }
    }

    @Test
    fun mentionsEmpty() = shots("empty-mentions") {
        Column {
            HopTopBar("Notifications")
            MascotEmptyState(MascotPose.LookingAround, "No mentions yet", "Replies, mentions and quotes of your posts gather here.")
        }
    }

    @Test
    fun invite() = shots("invite") { WithApp(onboarded = true) { InviteScreen() } }

    /** The end of an unanswered call as it settles: who, "No answer", and the lonely friend where the controls were. */
    @Test
    fun callNoAnswer() = shots("call-no-answer") { WithApp(onboarded = true) { _ ->
        val call = social.hop.call.CallUi("c1", friend, outgoing = true, state = social.hop.data.model.CallState.Ended("no answer"), video = false, cameraOn = false)
        androidx.compose.foundation.layout.Column(
            androidx.compose.ui.Modifier.fillMaxSize(),
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
        ) {
            androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.weight(0.7f))
            social.hop.ui.avatar.Avatar(friend, 132.dp)
            androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(24.dp))
            androidx.compose.material3.Text(friend.name, style = social.hop.ui.theme.HopTheme.type.display, color = social.hop.ui.theme.HopTheme.colors.text)
            androidx.compose.material3.Text(social.hop.ui.call.callStatus(call, now), style = social.hop.ui.theme.HopTheme.type.bodyLarge, color = social.hop.ui.theme.HopTheme.colors.secondary)
            androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.weight(1f))
            CallEndedFigure(call)
            androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(48.dp))
        }
    } }

    @Test
    fun backupIntro() = shots("backup-intro") { WithApp(onboarded = true) { social.hop.ui.backup.BackupWordsScreen() } }

    @Test
    fun threadError() = shots("empty-thread-error") {
        Column {
            HopTopBar("Post")
            MascotEmptyState(MascotPose.Worried, "Couldn't load this", "This post isn't on your phone.", action = "Try again", onAction = {})
        }
    }

    @Test
    fun bookmarksAndDrafts() {
        shots("empty-bookmarks") {
            Column {
                HopTopBar("Bookmarks")
                MascotEmptyState(MascotPose.LookingAround, "No bookmarks yet", "Tap the bookmark on a post to keep it here. Bookmarks stay on this phone; nobody is told.")
            }
        }
        shots("empty-drafts") {
            Column {
                HopTopBar("Drafts")
                MascotEmptyState(MascotPose.Sleeping, "No drafts", "When you leave a post unsent, it waits here. Drafts stay on this phone.")
            }
        }
    }

    @Test
    fun consent() {
        shots("consent-1-new") { social.hop.ui.onboarding.ConsentScreen(onAgree = {}, onBack = {}) }
        shots("consent-2-ticked") {
            social.hop.ui.onboarding.ConsentScreen(onAgree = {}, onBack = {}, initiallyTicked = social.hop.ui.onboarding.Consent.POINTS.map { it.tag }.toSet())
        }
        shots("consent-3-update-interstitial") { social.hop.ui.onboarding.ConsentScreen(onAgree = {}, onBack = null, update = true) }
        shots("consent-4-settings") { WithApp(onboarded = true) { social.hop.ui.onboarding.ConsentSettingsScreen(onBack = {}) } }
    }
}
