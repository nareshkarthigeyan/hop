package social.hop.screenshots

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.ui.LocalNavigator
import social.hop.ui.Navigator
import social.hop.ui.common.LocalAppContainer

/**
 * The polish pass (#118): the main app screens on the demo backend, light and dark, plus a
 * small phone (320 x 640 dp). These render what the fake backend has seeded at first
 * composition, so lists may be partly loaded; they are for checking type, spacing and buttons.
 */
class PolishShots : ScreenshotTest() {

    private val now = 1_765_400_000_000L

    @Composable
    private fun App(content: @Composable () -> Unit) {
        val container = remember { AppContainer(null, FakeBackend({ now }, startOnboarded = true), MemoryPrefs(), isDemo = true, clock = { now }) }
        val nav = Navigator(rememberNavController())
        CompositionLocalProvider(LocalAppContainer provides container, LocalNavigator provides nav) { content() }
    }

    private fun screen(name: String, small: Boolean = true, content: @Composable () -> Unit) {
        shots("polish-$name") { App(content) }
        if (small) shot("polish-$name-small", frame = Frame.Component) { Box(Modifier.size(320.dp, 640.dp)) { App(content) } }
    }

    @Test fun settings() = screen("settings") { social.hop.ui.settings.SettingsScreen() }
    @Test fun network() = screen("network", small = false) { social.hop.ui.network.NetworkScreen() }
    @Test fun home() = screen("home") { social.hop.ui.home.HomeScreen() }
    @Test fun messages() = screen("messages") { social.hop.ui.messages.MessagesScreen() }
    @Test fun notifications() = screen("notifications", small = false) { social.hop.ui.notifications.NotificationsScreen() }
    @Test fun invite() = screen("invite") { social.hop.ui.invite.InviteScreen() }
    @Test fun money() = screen("money", small = false) { social.hop.ui.money.MoneyScreen() }
    @Test fun editProfile() = screen("edit-profile") { social.hop.ui.settings.EditProfileScreen() }
    @Test fun profile() = screen("profile", small = false) { social.hop.ui.profile.ProfileScreen(null, null, isTab = true) }
}
