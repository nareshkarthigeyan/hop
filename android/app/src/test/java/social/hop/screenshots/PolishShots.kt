package social.hop.screenshots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.roborazziSystemPropertyOutputDirectory
import org.junit.Rule
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.ui.LocalNavigator
import social.hop.ui.Navigator
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.theme.HopTheme

/**
 * The polish pass (#118): the main app screens on the demo backend, light and dark, plus a
 * small phone (320 x 640 dp), after the demo data has loaded. For checking type, spacing
 * and buttons. Run: `./gradlew :app:recordRoborazziDebug --tests 'social.hop.screenshots.PolishShots'`.
 */
class PolishShots : ScreenshotTest() {
    @get:Rule val rule = createComposeRule()

    private val now = 1_765_400_000_000L

    @OptIn(ExperimentalRoborazziApi::class)
    private fun render(name: String, dark: Boolean, small: Boolean = false, content: @Composable () -> Unit) {
        val container = AppContainer(null, FakeBackend({ now }, startOnboarded = true), MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
        rule.setContent {
            HopTheme(darkTheme = dark, reducedMotion = true) {
                CompositionLocalProvider(LocalAppContainer provides container) {
                    val controller = rememberNavController()
                    val nav = remember(controller) { Navigator(controller) }
                    CompositionLocalProvider(LocalNavigator provides nav) {
                        val px = with(LocalDensity.current) { { n: Int -> n.toDp() } }
                        val size = if (small) Modifier.size(320.dp, 640.dp) else Modifier.size(px(Phone.WIDTH_PX), px(Phone.HEIGHT_PX))
                        Box(size.background(HopTheme.colors.background)) { content() }
                    }
                }
            }
        }
        // Let the demo backend's loads land (they run off the main thread).
        repeat(16) {
            Thread.sleep(150)
            rule.mainClock.advanceTimeBy(150)
            rule.waitForIdle()
        }
        rule.onRoot().captureRoboImage("${roborazziSystemPropertyOutputDirectory()}/$name.png")
    }

    @Test fun settingsLight() = render("polish-settings-light", dark = false) { social.hop.ui.settings.SettingsScreen() }
    @Test fun settingsDark() = render("polish-settings-dark", dark = true) { social.hop.ui.settings.SettingsScreen() }
    @Test fun settingsSmall() = render("polish-settings-small", dark = false, small = true) { social.hop.ui.settings.SettingsScreen() }
    @Test fun networkLight() = render("polish-network-light", dark = false) { social.hop.ui.network.NetworkScreen() }
    @Test fun networkDark() = render("polish-network-dark", dark = true) { social.hop.ui.network.NetworkScreen() }
    @Test fun homeLight() = render("polish-home-light", dark = false) { social.hop.ui.home.HomeScreen() }
    @Test fun homeDark() = render("polish-home-dark", dark = true) { social.hop.ui.home.HomeScreen() }
    @Test fun homeSmall() = render("polish-home-small", dark = false, small = true) { social.hop.ui.home.HomeScreen() }
    @Test fun messagesLight() = render("polish-messages-light", dark = false) { social.hop.ui.messages.MessagesScreen() }
    @Test fun messagesDark() = render("polish-messages-dark", dark = true) { social.hop.ui.messages.MessagesScreen() }
    @Test fun messagesSmall() = render("polish-messages-small", dark = false, small = true) { social.hop.ui.messages.MessagesScreen() }
    @Test fun notificationsLight() = render("polish-notifications-light", dark = false) { social.hop.ui.notifications.NotificationsScreen() }
    @Test fun notificationsDark() = render("polish-notifications-dark", dark = true) { social.hop.ui.notifications.NotificationsScreen() }
    @Test fun inviteLight() = render("polish-invite-light", dark = false) { social.hop.ui.invite.InviteScreen() }
    @Test fun inviteDark() = render("polish-invite-dark", dark = true) { social.hop.ui.invite.InviteScreen() }
    @Test fun inviteSmall() = render("polish-invite-small", dark = false, small = true) { social.hop.ui.invite.InviteScreen() }
    @Test fun moneyLight() = render("polish-money-light", dark = false) { social.hop.ui.money.MoneyScreen() }
    @Test fun moneyDark() = render("polish-money-dark", dark = true) { social.hop.ui.money.MoneyScreen() }
    @Test fun editProfileLight() = render("polish-edit-profile-light", dark = false) { social.hop.ui.settings.EditProfileScreen() }
    @Test fun editProfileDark() = render("polish-edit-profile-dark", dark = true) { social.hop.ui.settings.EditProfileScreen() }
    @Test fun editProfileSmall() = render("polish-edit-profile-small", dark = false, small = true) { social.hop.ui.settings.EditProfileScreen() }
    @Test fun profileLight() = render("polish-profile-light", dark = false) { social.hop.ui.profile.ProfileScreen(null, null, isTab = true) }
    @Test fun profileDark() = render("polish-profile-dark", dark = true) { social.hop.ui.profile.ProfileScreen(null, null, isTab = true) }
}
