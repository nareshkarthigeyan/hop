package social.hop.screenshots

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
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
import social.hop.ui.onboarding.LinkThisDeviceScreen
import social.hop.ui.settings.DevicesScreen
import social.hop.ui.theme.HopTheme

/**
 * multi-device (#126) on a phone, light and dark: Settings → Devices → Link a device, which
 * leads with reading the code the new device shows, and the onboarding screen that shows this
 * device's own code. The phone is the device with a camera, so it is the one whose scan panel
 * offers one. Run:
 * `./gradlew :app:recordRoborazziDebug --tests 'social.hop.screenshots.DeviceLinkShots'`.
 */
class DeviceLinkShots : ScreenshotTest() {
    @get:Rule val rule = createComposeRule()

    private val now = 1_765_400_000_000L

    @Composable
    private fun App(dark: Boolean, onboarded: Boolean, content: @Composable () -> Unit) {
        val container = remember {
            AppContainer(
                null,
                FakeBackend({ now }, startOnboarded = onboarded),
                MemoryPrefs(AppSettings(onboardingDone = onboarded, consentVersion = social.hop.ui.onboarding.Consent.VERSION)),
                isDemo = true,
                clock = { now },
            )
        }
        HopTheme(darkTheme = dark, reducedMotion = true) {
            CompositionLocalProvider(LocalAppContainer provides container) {
                val controller = rememberNavController()
                val nav = remember(controller) { Navigator(controller) }
                CompositionLocalProvider(LocalNavigator provides nav) { content() }
            }
        }
    }

    private fun waitTag(tag: String, ms: Long = 20_000) =
        rule.waitUntil(ms) { rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun save(name: String) {
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("${roborazziSystemPropertyOutputDirectory()}/$name.png")
    }

    private fun tap(tag: String) {
        waitTag(tag)
        rule.onNode(hasTestTag(tag), useUnmergedTree = true).performClick()
        rule.waitForIdle()
    }

    private fun devices(dark: Boolean) {
        val mode = if (dark) "dark" else "light"
        rule.setContent { App(dark, onboarded = true) { DevicesScreen() } }
        tap("link-device")
        save("devices-link-choose-$mode")
        tap("link-scan")
        waitTag("link-scan-input")
        save("devices-link-scan-$mode")
        rule.onNode(hasTestTag("link-scan-input"), useUnmergedTree = true).performTextInput(REQUEST)
        tap("link-scan-go")
        waitTag("link-digits")
        save("devices-link-scan-approve-$mode")
    }

    private fun thisDevice(dark: Boolean) {
        val mode = if (dark) "dark" else "light"
        rule.setContent { App(dark, onboarded = false) { LinkThisDeviceScreen(onBack = {}) } }
        waitTag("link-request-qr")
        save("link-this-device-code-$mode")
        waitTag("link-this-digits") // the demo scans it and dials a moment later
        save("link-this-device-digits-$mode")
        tap("link-paste-instead")
        waitTag("link-code-input")
        save("link-this-device-paste-$mode")
    }

    @Test fun devicesLight() = devices(dark = false)
    @Test fun devicesDark() = devices(dark = true)
    @Test fun thisDeviceLight() = thisDevice(dark = false)
    @Test fun thisDeviceDark() = thisDevice(dark = true)

    private companion object {
        /** A request code of the shape a new device shows. */
        const val REQUEST = "hopr1.k3m7q2x5vb4n6c7ztra5ws2dfg7hj4klk3m7q2x5vb4n6c7ztra5ws2dfg7hj4klk3m7q2x5vb4n6c7"
    }
}
