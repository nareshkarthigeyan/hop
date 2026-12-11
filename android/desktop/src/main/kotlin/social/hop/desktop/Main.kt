package social.hop.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.io.File
import social.hop.AppContainer
import social.hop.HopBuild
import social.hop.data.DataStorePrefs
import social.hop.data.HopBackend
import social.hop.data.UnavailableBackend
import social.hop.data.rust.RustBackend
import social.hop.platform.DesktopContext
import social.hop.platform.DesktopExit
import social.hop.platform.LocalPlatformContext
import social.hop.ui.HopRoot
import social.hop.ui.RootFrame

/** Hop for desktop: the phone app's screens in a desktop frame (docs/DESKTOP.md). */
fun main() {
    // Packaged app: hop-core sits in the app's resources folder.
    if (System.getProperty("jna.library.path") == null) {
        System.getProperty("compose.application.resources.dir")?.let { System.setProperty("jna.library.path", it) }
    }
    HopBuild.init(
        versionName = System.getProperty("hop.version") ?: "0.9.1",
        debug = System.getProperty("hop.debug") == "true",
        store = "desktop",
        updater = false,
        demoAvailable = false,
        joinDefaultPubs = true,
        updateFeedUrl = "",
    )
    val account = DeviceAccount.main()
    val app = DesktopApp.start(account)
    application {
        val state = rememberWindowState(size = DpSize(1180.dp, 820.dp))
        Window(onCloseRequest = ::exitApplication, title = "Hop", state = state) {
            window.minimumSize = java.awt.Dimension(420, 560)
            CompositionLocalProvider(LocalPlatformContext provides app.context) {
                HopRoot(app.container, frame = RootFrame.Desktop)
            }
        }
    }
}

/** The running app: context, backend and container for one [DeviceAccount]. */
class DesktopApp(val account: DeviceAccount, val context: DesktopContext, val container: AppContainer) {
    companion object {
        fun start(account: DeviceAccount, backend: HopBackend? = null): DesktopApp {
            DesktopExit.applyPendingSignOut(account.dataDir)
            val context = DesktopContext(account.dataDir)
            // Sign out (Settings) wipes the data folder, then starts over: back to onboarding.
            DesktopExit.onRestart = { relaunch() }
            val core = backend ?: openCore(account)
            val prefs = DataStorePrefs(context, demoDefault = false)
            val container = AppContainer(context, core, prefs, isDemo = false)
            container.platform.start()
            return DesktopApp(account, context, container)
        }

        /** hop-core through JNA: libhop_core next to the app (packaged) or from -Djna.library.path (development). */
        private fun openCore(account: DeviceAccount): HopBackend = try {
            account.coreDir.mkdirs()
            RustBackend(account.coreDir)
        } catch (e: Throwable) {
            System.err.println("hop: the core did not load: $e")
            UnavailableBackend("This build of Hop doesn't include the Hop core.")
        }

        /** Starts this app again in a new process (same command and arguments) and ends this one. */
        private fun relaunch() {
            val info = ProcessHandle.current().info()
            val cmd = buildList {
                add(info.command().orElse(File(System.getProperty("java.home"), "bin/java").path))
                addAll(info.arguments().map { it.toList() }.orElse(listOf("-cp", System.getProperty("java.class.path"), "social.hop.desktop.MainKt")))
            }
            runCatching { ProcessBuilder(cmd).inheritIO().start() }
            kotlin.system.exitProcess(0)
        }
    }
}
