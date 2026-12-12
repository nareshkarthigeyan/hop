package social.hop.jam

import dev.datlag.kcef.KCEF
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The desktop's web engine for the Jam's YouTube player: Chromium through KCEF (JetBrains'
 * CEF build), downloaded once, the first time I'm in a Jam, into the system's cache folder
 * (shared by every account here). Until it's ready, or if it can't be set up, the Jam says so and offers "Open in
 * browser"; the Jam itself (queue, chat, people) works either way.
 */
object DesktopJamEngine {
    sealed interface Status {
        /** Not asked for yet. */
        data object Idle : Status
        data object Locating : Status
        /** [percent] 0..100. */
        data class Downloading(val percent: Int) : Status
        data object Preparing : Status
        data object Ready : Status
        data object RestartNeeded : Status
        data class Failed(val reason: String) : Status
    }

    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Hop's own folder (set by the app at start); the engine lives in `jam-player/`. */
    @Volatile var baseDir: File? = null

    /** Off in tests and headless renders: nothing is downloaded there. */
    @Volatile var enabled: Boolean = !java.awt.GraphicsEnvironment.isHeadless()

    /**
     * Starts Hop again (the desktop app's own relaunch). KCEF can only finish setting Chromium up
     * in a fresh process after it unpacks it, so the app restarts itself once instead of asking.
     */
    @Volatile var relaunch: (() -> Unit)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false
    private var prefetchJob: kotlinx.coroutines.Job? = null

    /**
     * At launch: fetch and unpack the player in the background if it isn't here yet, without
     * starting Chromium. Starting it in the process that just downloaded it can't work (its
     * command line is fixed before the files exist), so downloading early means the first Jam
     * starts it cleanly, with no wait and no restart. [ensure] waits for this if it's running.
     */
    @Synchronized
    fun prefetch() {
        val base = baseDir ?: return
        if (!enabled || started || prefetchJob != null || installed(base)) return
        prefetchJob = scope.launch {
            runCatching {
                sweep(base)
                val builder = dev.datlag.kcef.KCEFBuilder().apply {
                    installDir(engineDir(base))
                    download { github { release(RELEASE) } }
                    progress {
                        onDownloading { p -> if (!started) _status.value = Status.Downloading(p.toInt().coerceIn(0, 100)) }
                        onExtracting { if (!started) _status.value = Status.Preparing }
                    }
                }
                // KCEF's own download-and-unpack step (no Chromium start); internal to KCEF, so
                // reached by name. If an update renames it this fails quietly and the first Jam
                // downloads as before.
                val install = dev.datlag.kcef.KCEFBuilder::class.java
                    .getMethod("install\$kcef", kotlin.coroutines.Continuation::class.java)
                kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { c -> install.invoke(builder, c) }
                macPaths(engineDir(base)) // the app bundle the helpers need, ahead of time
                log("the video player is downloaded (installed=${installed(base)})")
            }.onFailure { log("downloading the video player ahead of time failed", it) }
            if (!started) _status.value = Status.Idle
        }
    }

    val ready: Boolean get() = _status.value == Status.Ready

    /**
     * The engine release that matches the JCEF classes Hop is built with (KCEF 2025.03.23). Left
     * to itself KCEF fetches JetBrains' newest runtime, whose Chromium speaks a newer JCEF than
     * our classes: it starts, then every page load fails (NoSuchMethodError, missing
     * CefResourceReadCallback_N). Change this together with the kcef version.
     */
    const val RELEASE = "jbr-release-21.0.6b895.97"

    /** Each release in its own folder, so a mismatched older download is never picked up. */
    private fun engineDir(base: File) = File(base, "jam-player/$RELEASE/bundle")

    /** Earlier downloads (other releases, or the unversioned folder) are 500 MB each: gone. */
    private fun sweep(base: File) {
        val root = File(base, "jam-player")
        root.listFiles()?.forEach { f ->
            if (f.name != RELEASE && f.name != "cache" && f.name != "restarted") runCatching { f.deleteRecursively() }
        }
    }

    /**
     * KCEF writes `install.lock` as the last step of a good install, and reads it to decide
     * whether it may skip the download. A half-unpacked folder is not an install, so the lock is
     * the only honest answer here.
     */
    private fun installed(base: File) = File(engineDir(base), "install.lock").isFile

    /** Already downloaded: starting it needs no download (and no progress worth showing). */
    fun installed(): Boolean = baseDir?.let { installed(it) } == true

    /**
     * Where Chromium is inside the download, on a Mac. The bundle is laid out for JetBrains' own
     * Java, so left alone JCEF looks for Chromium next to whatever Java runs Hop (Homebrew's, the
     * packaged app's), finds nothing and crashes in native code. Null elsewhere, or before the
     * download (then KCEF's defaults stand, and the next run gets here).
     */
    /**
     * A Jam starts and moves playback from Hop, never from a click inside the page, and Chromium
     * won't start sound without one: the video sat at "not started" forever. The phone's web view
     * turns the same rule off (mediaPlaybackRequiresUserGesture = false).
     */
    internal val PLAYER_SWITCHES = arrayOf("--autoplay-policy=no-user-gesture-required")

    internal class MacPaths(val args: Array<String>, val helper: String)

    internal fun macPaths(bundle: File): MacPaths? {
        if (!System.getProperty("os.name").orEmpty().lowercase().contains("mac")) return null
        // JetBrains has shipped two layouts: the framework straight in Frameworks/, or inside a
        // cef_server.app there. Find it rather than assume one.
        val framework = File(bundle, "Frameworks").walkTopDown().maxDepth(4)
            .firstOrNull { it.isDirectory && it.name == "Chromium Embedded Framework.framework" } ?: return null
        var frameworks = framework.parentFile
        if (!File(frameworks, "jcef Helper.app/Contents/MacOS/jcef Helper").isFile) return null
        // Chromium's helpers find the main process by the bundle id of the app around them, and
        // the main process registers under its main bundle's id. With no .app around the
        // framework the two disagree and every helper quits ("Mach rendezvous failed"). So when
        // the download has none, wrap it in a tiny one and use its paths for both sides.
        var app = frameworks.parentFile?.parentFile?.takeIf { it.name.endsWith(".app") }
        if (app == null) {
            app = wrapper(bundle, frameworks) ?: return null
            frameworks = File(app, "Contents/Frameworks")
        }
        val fw = File(frameworks, framework.name)
        val helper = File(frameworks, "jcef Helper.app/Contents/MacOS/jcef Helper")
        val args = arrayListOf(
            "--framework-dir-path=${fw.absolutePath}",
            "--main-bundle-path=${app.absolutePath}",
            "--browser-subprocess-path=${helper.absolutePath}",
        )
        return MacPaths(args.toTypedArray(), helper.absolutePath)
    }

    /** `HopJam.app` beside the download: an Info.plist and a link to its Frameworks. */
    private fun wrapper(bundle: File, frameworks: File): File? = runCatching {
        val app = File(bundle, "HopJam.app")
        // The helpers look the main process up under their own id, so the wrapper carries it.
        val helperPlist = File(frameworks, "jcef Helper.app/Contents/Info.plist").readText()
        val id = Regex("<key>CFBundleIdentifier</key>\\s*<string>([^<]+)</string>").find(helperPlist)
            ?.groupValues?.get(1) ?: "org.jcef.jcef.helper"
        val contents = File(app, "Contents").apply { mkdirs() }
        File(contents, "Info.plist").writeText(
            """<?xml version="1.0" encoding="UTF-8"?>
            |<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            |<plist version="1.0"><dict>
            |<key>CFBundleIdentifier</key><string>$id</string>
            |<key>CFBundleName</key><string>Hop</string>
            |<key>CFBundlePackageType</key><string>APPL</string>
            |</dict></plist>
            |""".trimMargin(),
        )
        val link = File(contents, "Frameworks").toPath()
        if (!java.nio.file.Files.exists(link)) java.nio.file.Files.createSymbolicLink(link, frameworks.toPath())
        app
    }.getOrNull()

    /**
     * Once per install: the marker says this install already restarted Hop, so a second failure
     * reports itself instead of restarting again (a relaunch loop would be worse than no video).
     */
    private fun restartMarker(base: File) = File(base, "jam-player/restarted")

    /** Starts the engine (downloading it first if needed); [status] follows. Once per run. */
    @Synchronized
    fun ensure() {
        if (started) return
        val base = baseDir
        if (!enabled || base == null) {
            _status.value = Status.Failed("The video player isn't available here.")
            return
        }
        started = true
        _status.value = Status.Locating
        scope.launch {
            prefetchJob?.join()
            // The real reason the engine didn't come up. KCEF reports it through onError and can
            // then ask for a restart on top, so without keeping it the only thing left on screen
            // is "restart Hop", which is useless when the restart can't help.
            var failure: Throwable? = null
            runCatching {
                KCEF.init(
                    builder = {
                        sweep(base)
                        installDir(engineDir(base))
                        download { github { release(RELEASE) } }
                        // Before Chromium starts: now if it's already here, otherwise the moment
                        // the download is unpacked (KCEF starts it in this same process).
                        val builder = this
                        var pathsSet = false
                        val setPaths = {
                            if (!pathsSet) macPaths(engineDir(base))?.let { m ->
                                pathsSet = true
                                builder.addArgs(*m.args)
                                // The loader reads the startup args; Chromium itself reads its
                                // command line, which JCEF builds from the app handler's args.
                                builder.appHandler(KCEF.AppHandler(m.args + PLAYER_SWITCHES))
                                builder.settings { browserSubProcessPath = m.helper }
                            }
                        }
                        // Chromium's command line comes from the app handler's args.
                        builder.appHandler(KCEF.AppHandler(PLAYER_SWITCHES))
                        setPaths()
                        // Downloaded just now: Chromium's command line was fixed before its paths
                        // existed, and starting it here dies in native code (no ICU data). A new
                        // process starts it with every path in place, so restart once instead.
                        val fresh = !pathsSet && macPaths(engineDir(base)) == null &&
                            System.getProperty("os.name").orEmpty().lowercase().contains("mac")
                        progress {
                            onLocating { _status.value = Status.Locating }
                            onDownloading { p -> _status.value = Status.Downloading(p.toInt().coerceIn(0, 100)) }
                            onExtracting { _status.value = Status.Preparing }
                            onInstall { setPaths(); _status.value = Status.Preparing }
                            onInitializing {
                                _status.value = Status.Preparing
                                if (fresh && relaunch != null && !restartMarker(base).isFile) {
                                    log("the video player was just downloaded: restarting Hop to start it")
                                    runCatching { restartMarker(base).apply { parentFile?.mkdirs() }.writeText("") }
                                    relaunch?.invoke()
                                } else {
                                    setPaths()
                                }
                            }
                            onInitialized {
                                clearRestartMarker(base)
                                _status.value = Status.Ready
                            }
                        }
                        settings {
                            cachePath = File(base, "jam-player/cache").absolutePath
                        }
                    },
                    onError = { e ->
                        if (e != null) failure = e
                        log("setting up the video player failed", e)
                        _status.value = Status.Failed(e?.message ?: "Couldn't set up the video player.")
                    },
                    onRestartRequired = { onRestartRequired(base, failure) },
                )
            }.onFailure { e ->
                log("setting up the video player failed", e)
                _status.value = Status.Failed(e.message ?: "Couldn't set up the video player.")
            }
        }
    }

    /**
     * KCEF unpacked Chromium but couldn't start it in this process. That is normal for the very
     * first run; a new process picks the install up. Restart Hop once, by ourselves, and only
     * when the install really did complete, so a failing install can't put the app in a loop.
     */
    private fun onRestartRequired(base: File, failure: Throwable?) {
        val marker = restartMarker(base)
        val again = marker.isFile
        log("the video player needs a new process (installed=${installed(base)}, restarted already=$again)", failure)
        val restart = relaunch
        if (!installed(base) || again || restart == null) {
            // Nothing a restart would fix: say what actually went wrong, when we know it.
            _status.value = failure?.message?.let { Status.Failed(it) }
                ?: if (again) Status.Failed("The video player couldn't start on this computer.") else Status.RestartNeeded
            return
        }
        runCatching { marker.parentFile?.mkdirs(); marker.writeText("") }
        _status.value = Status.Preparing
        runCatching { restart() }.onFailure {
            log("restarting Hop failed", it)
            _status.value = Status.RestartNeeded
        }
    }

    /** The engine is set up: a later run must not keep thinking it already restarted for it. */
    private fun clearRestartMarker(base: File) {
        runCatching { restartMarker(base).delete() }
    }

    private fun log(what: String, e: Throwable? = null) {
        System.err.println("hop/jam: $what${e?.let { ": $it" } ?: ""}")
    }

    /** Screenshots: show [s] without starting anything. */
    internal fun preview(s: Status) {
        _status.value = s
    }

    /** At quit: Chromium's processes end with Hop. */
    fun shutdown() {
        if (started) runCatching { KCEF.disposeBlocking() }
    }
}
