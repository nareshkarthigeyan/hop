package social.hop.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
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
import java.nio.file.Files
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.data.fake.FakeDevices
import social.hop.platform.DesktopContext
import social.hop.platform.LocalPlatformContext
import social.hop.ui.HopRoot
import social.hop.ui.RootFrame
import social.hop.ui.settings.SettingsRoutes
import social.hop.ui.theme.ThemeMode

/**
 * multi-device (#126), both directions of linking, driven headlessly on the demo backend (an
 * offscreen scene; clicks and typing through the semantics tree, no emulator and no core).
 *
 * The computer is the device with no camera, so it is also the one that proves the paths that
 * do not use one: pasting the code the new device shows into Settings → Devices, and showing
 * this computer's own code in onboarding.
 */
@OptIn(ExperimentalTestApi::class)
class LinkScanUiTest {
    private companion object {
        const val W = 1180
        const val H = 820
        const val SCALE = 2f

        /** A request code of the shape a new device shows. */
        const val REQUEST = "hopr1.k3m7q2x5vb4n6c7ztra5ws2dfg7hj4klk3m7q2x5vb4n6c7ztra5ws2dfg7hj4klk3m7q2x5vb4n6c7"
    }

    private val now = System.currentTimeMillis()

    private fun app(onboarded: Boolean): AppContainer {
        val dir = Files.createTempDirectory("hop-desktop-linkscan").toFile()
        val backend = FakeBackend({ now }, startOnboarded = onboarded, fakeDevices = FakeDevices { now })
        val prefs = MemoryPrefs(AppSettings(onboardingDone = onboarded, consentVersion = if (onboarded) social.hop.ui.onboarding.Consent.VERSION else 0))
        return AppContainer(DesktopContext(dir), backend, prefs, isDemo = true, clock = { now }).apply {
            feedLocal.setThemeMode(ThemeMode.Light)
        }
    }

    private class Owner : LifecycleOwner, ViewModelStoreOwner {
        val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
        override val viewModelStore = ViewModelStore()
    }

    private fun flow(onboarded: Boolean = true, route: String?, steps: Flow.() -> Unit) {
        val container = app(onboarded)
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
            val flow = Flow(this)
            // A slow machine (CI) can run the root's first navigation before the graph exists and stay on the
            // splash; open the route the way the root would.
            if (route != null) flow.reach(route)
            flow.steps()
        }
    }

    private inner class Flow(val ui: androidx.compose.ui.test.DesktopComposeUiTest) {
        /** Lets real work (the demo's own delays) and animations land. */
        fun settle(ms: Long = 400) {
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end) {
                ui.mainClock.advanceTimeBy(50)
                Thread.sleep(25)
            }
            ui.waitForIdle()
        }

        fun reach(route: String) {
            val end = System.currentTimeMillis() + 10_000
            fun at() = social.hop.ui.DesktopLayout.navigator?.controller?.currentDestination?.route
            while (System.currentTimeMillis() < end && at() != route) {
                settle(200)
                if (at() == social.hop.ui.Routes.SPLASH) social.hop.ui.DesktopLayout.navigator?.let { nav -> ui.runOnUiThread { nav.go(route) } }
            }
        }

        fun has(tag: String): Boolean = ui.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

        fun node(tag: String): SemanticsNodeInteraction = ui.onNodeWithTag(tag, useUnmergedTree = true)

        /** Waits for [tag] to appear, failing with its name rather than a timeout. */
        fun await(tag: String, ms: Long = 8_000): SemanticsNodeInteraction {
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end && !has(tag)) settle(100)
            assertTrue("$tag never appeared", has(tag))
            return node(tag)
        }

        fun click(tag: String) {
            val node = await(tag)
            runCatching { node.performScrollTo() } // inside a scrolling page, or not
            node.performClick()
            settle()
        }

        fun type(tag: String, text: String) {
            await(tag).performTextInput(text)
            settle()
        }
    }

    /**
     * Settings → Devices → Link a device offers both directions, and the one it leads with is
     * reading the code the new device shows. With no camera here the code is pasted, which is
     * also the only way an emulator or a laptop can be driven.
     */
    @Test fun aScannedCodeBringsUpTheApprovalSheet() = flow(route = SettingsRoutes.DEVICES) {
        click("link-device")
        await("link-scan")
        await("link-show-code")
        click("link-scan")
        type("link-scan-input", REQUEST)
        click("link-scan-go")
        // The sheet gate used to want a code this device had shown, so a scan never reached it.
        await("link-digits").assertIsDisplayed()
        await("link-approve")
        click("link-history-${social.hop.data.LinkHistory.ALL}")
        click("link-approve")
        await("device-revoke") // the laptop is in the list, with its row of actions
    }

    /** The other direction is still there, with its QR and its code. */
    @Test fun aShownCodeStillHasItsQrAndItsText() = flow(route = SettingsRoutes.DEVICES) {
        click("link-device")
        click("link-show-code")
        await("link-qr").assertIsDisplayed()
        await("link-code").assertIsDisplayed()
    }

    /**
     * Onboarding on a computer: it shows its own code to be scanned, with the digits when the
     * other device dials, and keeps the pasted-code path one click away.
     */
    @Test fun thisComputerShowsACodeAndKeepsThePastePath() = flow(onboarded = false, route = null) {
        // Past the splash. (In this harness the root's first navigation can run before the graph
        // exists, leaving the splash up; open onboarding as the root would.)
        settle(1200)
        val nav = social.hop.ui.DesktopLayout.navigator
        if (nav?.controller?.currentDestination?.route == social.hop.ui.Routes.SPLASH) ui.runOnUiThread { nav.toOnboarding() }
        click("link-this-device-open")
        social.hop.ui.onboarding.Consent.POINTS.forEach { click(it.tag) }
        click("consent-agree")
        await("link-request-qr").assertIsDisplayed()
        await("link-request-code").assertIsDisplayed()
        await("link-request-copy")
        // The demo dials this device a moment later, as a main device that scanned it would.
        await("link-this-digits").assertIsDisplayed()
        click("link-paste-instead")
        await("link-code-input")
        await("link-this-go")
        assertTrue("the code it was showing is gone", !has("link-request-qr"))
    }
}
