package social.hop.screenshots

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.navigation.compose.rememberNavController
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.ui.LocalNavigator
import social.hop.ui.Navigator
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopTopBar
import social.hop.ui.mascot.MascotEmptyState
import social.hop.ui.mascot.MascotPose
import social.hop.ui.mascot.MascotPoseGrid
import social.hop.ui.onboarding.FlowContext
import social.hop.ui.onboarding.OnboardingContent
import social.hop.ui.onboarding.OnboardingState
import social.hop.ui.onboarding.OnboardingStep
import social.hop.ui.onboarding.OnboardingViewModel
import social.hop.ui.theme.HopPalette

/**
 * The mascot in every palette (dark, plus the poses in light): `themes-<palette>-<screen>-<mode>.png`.
 * New palettes are picked up automatically.
 */
class ThemeShots : ScreenshotTest() {

    private val now = 1_765_400_000_000L

    @Composable
    private fun WithApp(content: @Composable (AppContainer) -> Unit) {
        val container = remember { AppContainer(null, FakeBackend({ now }), MemoryPrefs(), isDemo = true, clock = { now }) }
        CompositionLocalProvider(LocalAppContainer provides container, LocalNavigator provides Navigator(rememberNavController())) { content(container) }
    }

    @Composable
    private fun Step(state: OnboardingState) = WithApp { container ->
        val vm = remember { OnboardingViewModel(container).also { it.showForTest(state) } }
        OnboardingContent(vm)
    }

    private fun each(name: String, dark: Boolean = true, content: @Composable () -> Unit) {
        for (p in HopPalette.entries) {
            shot("themes-${p.name.lowercase()}-$name-${if (dark) "dark" else "light"}", dark = dark, palette = p, content = content)
        }
    }

    @Test
    fun poses() {
        each("poses") { MascotPoseGrid() }
        each("poses", dark = false) { MascotPoseGrid() }
    }

    @Test
    fun onboarding() {
        val ctx = FlowContext(needsNotifications = true, needsBattery = true)
        each("onboarding-welcome") { Step(OnboardingState(OnboardingStep.Welcome, ctx = ctx)) }
        each("onboarding-done") { Step(OnboardingState(OnboardingStep.Guidelines, ctx = ctx)) }
    }

    @Test
    fun emptyStates() {
        each("empty-notifications") {
            Column {
                HopTopBar("Notifications")
                MascotEmptyState(MascotPose.Sleeping, "No notifications yet", "Likes, replies and friend requests arrive here as your friends' phones sync with yours.")
            }
        }
        each("empty-thread-error") {
            Column {
                HopTopBar("Post")
                MascotEmptyState(MascotPose.Worried, "Couldn't load this", "This post isn't on your phone.", action = "Try again", onAction = {})
            }
        }
    }
}
