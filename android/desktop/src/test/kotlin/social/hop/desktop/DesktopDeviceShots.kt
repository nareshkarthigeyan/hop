package social.hop.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToLog
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.awaitCancellation
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.Assume.assumeTrue
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.DeviceInfo
import social.hop.data.DeviceKind
import social.hop.data.LinkPreview
import social.hop.data.MemoryPrefs
import social.hop.data.PendingRequest
import social.hop.data.SessionChoice
import social.hop.data.fake.FakeBackend
import social.hop.data.fake.FakeDevices
import social.hop.data.model.NodeConfig
import social.hop.data.model.Profile
import social.hop.platform.DesktopContext
import social.hop.platform.LocalPlatformContext
import social.hop.ui.HopRoot
import social.hop.ui.RootFrame
import social.hop.ui.settings.SettingsRoutes
import social.hop.ui.theme.ThemeMode

/**
 * multi-device (#126) on the desktop, headless (an offscreen scene; clicks and typing through
 * the semantics tree): Settings → Devices as the main device (the list, the link code, approving
 * a laptop) and as a linked computer, Settings → Account on a linked computer, and linking this
 * computer from onboarding. Light and dark. Run with -Phop.shotsRun=true.
 */
@OptIn(ExperimentalTestApi::class)
class DesktopDeviceShots {
    private companion object {
        const val W = 1180
        const val H = 820
        const val SCALE = 2f
        const val DAY = 24L * 3600 * 1000

        /** A request code of the shape a new device shows, to paste into "Scan a code". */
        const val REQUEST = "hopr1.k3m7q2x5vb4n6c7ztra5ws2dfg7hj4klk3m7q2x5vb4n6c7ztra5ws2dfg7hj4klk3m7q2x5vb4n6c7"
    }

    private val now = System.currentTimeMillis()

    /** The demo's devices, plus a phone already linked; or this computer as a linked device. */
    private inner class ShotDevices(private val linked: Boolean) : FakeDevices({ now }) {
        override suspend fun isLinkedDevice() = linked

        override suspend fun devices(): List<DeviceInfo> =
            if (linked) {
                listOf(
                    DeviceInfo("main-phone", "Pixel 8", DeviceKind.PHONE, isMain = true, thisDevice = false, addedMs = now - 400 * DAY, lastActiveMs = now - 60_000, session = null, endsMs = null),
                    DeviceInfo("this-mac", "Studio Mac", DeviceKind.DESKTOP, isMain = false, thisDevice = true, addedMs = now - 2 * DAY, lastActiveMs = now, session = SessionChoice.days(30), endsMs = now + 28 * DAY),
                )
            } else {
                super.devices() + DeviceInfo("tablet-1", "Galaxy Tab", DeviceKind.TABLET, isMain = false, thisDevice = false, addedMs = now - 9 * DAY, lastActiveMs = now - 3 * 3600_000, session = SessionChoice.days(30), endsMs = now + 21 * DAY)
            }

        override suspend fun sessionLeftMs(): Long? = if (linked) 28 * DAY + 5 * 3600_000 else null

        override suspend fun pendingRequests(): List<PendingRequest> =
            if (linked) {
                listOf(
                    PendingRequest("req-a1", now - 120_000, failed = false, reason = null, summary = "Post: \"Kiln day, finally\""),
                    PendingRequest("req-b2", now - 3600_000, failed = true, reason = "Your main device couldn't send it", summary = "Message to Maya Okafor"),
                )
            } else {
                emptyList()
            }

        override suspend fun linkPrepare(code: String) = LinkPreview("northernkestrel", "482913")

        override suspend fun linkThisDevice(code: String, name: String, kind: Int, config: NodeConfig): Profile = awaitCancellation()
    }

    private fun app(dark: Boolean, linked: Boolean, onboarded: Boolean): AppContainer {
        val dir = Files.createTempDirectory("hop-desktop-devices").toFile()
        val backend = FakeBackend({ now }, startOnboarded = onboarded, fakeDevices = ShotDevices(linked))
        val prefs = MemoryPrefs(AppSettings(onboardingDone = onboarded, consentVersion = if (onboarded) social.hop.ui.onboarding.Consent.VERSION else 0))
        return AppContainer(DesktopContext(dir), backend, prefs, isDemo = true, clock = { now }).apply {
            feedLocal.setThemeMode(if (dark) ThemeMode.Dark else ThemeMode.Light)
        }
    }

    private class Owner : LifecycleOwner, ViewModelStoreOwner {
        val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
        override val viewModelStore = ViewModelStore()
    }

    /**
     * Opens [route] (null: the first screen) on a desktop app and runs [steps], which call
     * [snap] for each picture; once in light and once in dark.
     */
    private fun flow(linked: Boolean = false, onboarded: Boolean = true, route: String?, steps: Flow.() -> Unit) {
        assumeTrue("screenshots: -Phop.shotsRun=true", System.getProperty("hop.shots.run") == "true")
        for (dark in listOf(false, true)) {
            val container = app(dark, linked, onboarded)
            runDesktopComposeUiTest((W * SCALE).toInt(), (H * SCALE).toInt()) {
                val owner = Owner()
                setContent {
                    CompositionLocalProvider(
                        LocalDensity provides Density(SCALE),
                        LocalLifecycleOwner provides owner,
                        LocalViewModelStoreOwner provides owner,
                        LocalPlatformContext provides container.context!!,
                    ) {
                        HopRoot(container, deepLink = route, reducedMotion = true, frame = RootFrame.Desktop)
                    }
                }
                waitForIdle()
                Flow(this, if (dark) "dark" else "light").steps()
            }
        }
    }

    private inner class Flow(val ui: androidx.compose.ui.test.DesktopComposeUiTest, val mode: String) {
        fun settle(ms: Long = 600) {
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end) {
                ui.mainClock.advanceTimeBy(50)
                Thread.sleep(25)
            }
            ui.waitForIdle()
        }

        fun snap(name: String) {
            settle()
            val bmp = ui.onRoot().captureToImage().asSkiaBitmap()
            val png = Image.makeFromBitmap(bmp).encodeToData(EncodedImageFormat.PNG)!!.bytes
            File(Headless.outDir, "desktop-$name-$mode.png").writeBytes(png)
        }

        fun click(tag: String) {
            val node = ui.onNodeWithTag(tag, useUnmergedTree = true)
            runCatching { node.performScrollTo() } // inside a scrolling page, or not
            node.performClick()
            settle()
        }

        fun type(tag: String, text: String) {
            ui.onNodeWithTag(tag, useUnmergedTree = true).performTextInput(text)
            settle()
        }
    }

    /** The main device's list; "Link a device" offers both directions; then the code it shows. */
    @Test fun mainDevice() = flow(route = SettingsRoutes.DEVICES) {
        settle(1200)
        snap("devices-main")
        click("link-device")
        snap("devices-link-choose")
        click("link-show-code")
        snap("devices-link-code")
        settle(FakeDevices.DEMO_ASK_AFTER_MS + 800) // the demo laptop asks
        snap("devices-link-approve")
    }

    /** The direction a computer needs: the code the new device shows, read in and approved. */
    @Test fun scanADevice() = flow(route = SettingsRoutes.DEVICES) {
        settle(1200)
        click("link-device")
        click("link-scan")
        snap("devices-link-scan")
        type("link-scan-input", REQUEST)
        click("link-scan-go")
        snap("devices-link-scan-approve")
    }

    /** This computer as a linked device: its session, what waits for the main device, sign out. */
    @Test fun linkedDevice() = flow(linked = true, route = SettingsRoutes.DEVICES) {
        settle(1200)
        snap("devices-linked")
    }

    /** Settings → Account on a linked computer: no backup words or Delete account here. */
    @Test fun linkedAccount() = flow(linked = true, route = "settings/account") {
        settle(1200)
        snap("settings-account-linked")
    }

    /** Settings → Account on a main computer: the short note about linking instead of the warning. */
    @Test fun mainAccount() = flow(route = "settings/account") {
        settle(1200)
        snap("settings-account-main")
    }

    /**
     * Onboarding: "I already use Hop on another device" shows this computer's own code for a
     * phone to scan, the digits when it is dialed, and the pasted-code path behind one click.
     */
    @Test fun linkThisComputer() = flow(onboarded = false, route = null) {
        // Past the splash. (In this test harness the root's first navigation can run before the
        // graph exists, leaving the splash up; open onboarding as the root would.)
        settle(1200)
        val nav = social.hop.ui.DesktopLayout.navigator
        if (nav?.controller?.currentDestination?.route == social.hop.ui.Routes.SPLASH) ui.runOnUiThread { nav.toOnboarding() }
        repeat(40) { if (ui.onAllNodesWithTag("link-this-device-open", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) settle(250) }
        snap("link-welcome")
        click("link-this-device-open")
        snap("link-consent") // a new device agrees too, before linking
        social.hop.ui.onboarding.Consent.POINTS.forEach { click(it.tag) }
        click("consent-agree")
        snap("link-show-this-code")
        settle(FakeDevices.DEMO_ASK_AFTER_MS + 800) // the demo scans it and dials
        snap("link-scanned-digits")
        click("link-paste-instead")
        snap("link-enter-code")
        type("link-code-input", "hopd1.q7x2m9c4k8v3n5b6")
        click("link-this-go")
        snap("link-compare-digits")
    }
}
