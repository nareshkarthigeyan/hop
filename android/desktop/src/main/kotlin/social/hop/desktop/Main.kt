package social.hop.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import java.io.File
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.HopBuild
import social.hop.data.DataStorePrefs
import social.hop.data.HopBackend
import social.hop.data.UnavailableBackend
import social.hop.data.rust.RustBackend
import social.hop.platform.DesktopContext
import social.hop.platform.DesktopEvents
import social.hop.platform.DesktopExit
import social.hop.platform.DesktopNotifier
import social.hop.platform.LocalPlatformContext
import social.hop.platform.readAsset
import social.hop.ui.DesktopLayout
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
        // Closing the window keeps Hop running in the tray (menu bar on macOS): messages, calls
        // and notifications keep arriving. Quit (tray menu, Cmd+Q) stops the node.
        var visible by remember { mutableStateOf(true) }
        val tray = rememberTrayState()
        val quit = {
            app.quit()
            social.hop.jam.DesktopJamEngine.shutdown()
            exitApplication()
        }
        LaunchedEffect(tray) {
            DesktopNotifier.sink = { n ->
                tray.sendNotification(
                    Notification(n.title, n.body, if (n.kind == DesktopNotifier.Kind.Call) Notification.Type.Warning else Notification.Type.Info),
                )
            }
        }
        Tray(
            icon = HopTrayIcon,
            state = tray,
            tooltip = "Hop",
            onAction = { visible = true },
            menu = {
                Item("Open Hop", onClick = { visible = true })
                Item("New post", onClick = { visible = true; DesktopLayout.shortcut(DesktopLayout.Shortcut.NewPost) })
                Separator()
                Item("Quit Hop", onClick = quit)
            },
        )
        val state = rememberWindowState(size = DpSize(1180.dp, 820.dp))
        Window(
            onCloseRequest = { visible = false },
            visible = visible,
            title = "Hop",
            state = state,
            onPreviewKeyEvent = ::shortcut,
        ) {
            LaunchedEffect(Unit) {
                social.hop.platform.DesktopWindow.current = window
                social.hop.jam.JamPlayback.player.value?.attach()
                window.minimumSize = java.awt.Dimension(420, 560)
                window.addWindowFocusListener(object : java.awt.event.WindowFocusListener {
                    override fun windowGainedFocus(e: java.awt.event.WindowEvent?) {
                        DesktopNotifier.windowFocused = true
                        social.hop.data.DeviceEvents.used(app.container) // a linked device's idle limit
                    }
                    override fun windowLostFocus(e: java.awt.event.WindowEvent?) { DesktopNotifier.windowFocused = false }
                })
                FileDrop.install(window, app.container)
            }
            CompositionLocalProvider(LocalPlatformContext provides app.context) {
                HopRoot(app.container, frame = RootFrame.Desktop)
            }
        }
    }
}

/**
 * The window's keyboard shortcuts: Esc back, Cmd/Ctrl+K search, Cmd/Ctrl+N new post,
 * Cmd/Ctrl+, settings, Cmd/Ctrl+1…5 the tabs. Text fields get their keys first except these.
 */
private fun shortcut(e: KeyEvent): Boolean {
    if (e.type != KeyEventType.KeyDown) return false
    val cmd = if (System.getProperty("os.name").startsWith("Mac")) e.isMetaPressed else e.isCtrlPressed
    val s = when {
        e.key == Key.Escape -> DesktopLayout.Shortcut.Back
        cmd && e.key == Key.K -> DesktopLayout.Shortcut.Search
        cmd && e.key == Key.N -> DesktopLayout.Shortcut.NewPost
        cmd && e.key == Key.Comma -> DesktopLayout.Shortcut.Settings
        cmd && e.key in tabKeys -> DesktopLayout.Shortcut.Tab(tabKeys.indexOf(e.key))
        else -> return false
    }
    return DesktopLayout.shortcut(s)
}

private val tabKeys = listOf(Key.One, Key.Two, Key.Three, Key.Four, Key.Five)

/** The running app: context, backend and container for one [DeviceAccount]. */
class DesktopApp(account: DeviceAccount, val context: DesktopContext, val container: AppContainer) {
    /** This computer's account and its role; [DeviceAccount.Role.Linked] once the core says so. */
    @Volatile var account: DeviceAccount = account
        private set

    /** Stops the node before the process ends. */
    fun stop() {
        (container.backend as? RustBackend)?.let { b -> kotlinx.coroutines.runBlocking { runCatching { kotlinx.coroutines.withTimeout(3_000) { b.close() } } } }
    }

    /**
     * Quit (tray menu, Cmd+Q): stops the node. A linked device whose session is "until Hop
     * closes" is erased here: the core drops its keys, then this computer's data folder goes.
     */
    fun quit() {
        val wipe = kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(3_000) { social.hop.data.DeviceEvents.closing(container) } ?: false }
        stop()
        if (wipe) {
            DesktopExit.markSignOut(account.dataDir) // finished at the next start if this is cut short
            DesktopExit.applyPendingSignOut(account.dataDir)
        }
    }

    /** Reads the role from the core (it knows whether this computer was linked). */
    suspend fun refreshRole() {
        val linked = runCatching { container.backend.isLinkedDevice() }.getOrDefault(false)
        account = account.copy(role = if (linked) DeviceAccount.Role.Linked else DeviceAccount.Role.Main)
    }

    companion object {
        fun start(account: DeviceAccount, backend: HopBackend? = null): DesktopApp {
            DesktopExit.applyPendingSignOut(account.dataDir)
            val context = DesktopContext(account.dataDir)
            // The games' bundled lists, read from assets/games the first time a card needs them.
            social.hop.data.GameContent.install { path -> context.readAsset(path) }
            // Sign out (Settings) wipes the data folder, then starts over: back to onboarding.
            DesktopExit.onRestart = { relaunch() }
            val core = backend ?: openCore(account)
            val prefs = DataStorePrefs(context, demoDefault = false)
            val container = AppContainer(context, core, prefs, isDemo = false)
            container.platform.start()
            DesktopEvents.start(container)
            // multi-device (#126): signed out from the main device, or made the main device.
            social.hop.data.DeviceEvents.start(container)
            // The Jam's video player (Chromium) is shared by every account on this computer.
            social.hop.jam.DesktopJamEngine.baseDir = DeviceAccount.engineCacheDir()
            // Chromium can only start in a process that did not just unpack it, so the first
            // Jam finishes setting it up by starting Hop again instead of asking the user to.
            social.hop.jam.DesktopJamEngine.relaunch = { relaunch() }
            // First launch: the Jam's player downloads now, in the background, ready for the first Jam.
            social.hop.jam.DesktopJamEngine.prefetch()
            social.hop.jam.JamPlayback.start(container)
            return DesktopApp(account, context, container).also { app -> container.scope.launch { app.refreshRole() } }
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
