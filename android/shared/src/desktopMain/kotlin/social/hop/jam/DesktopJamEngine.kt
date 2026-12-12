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

    val ready: Boolean get() = _status.value == Status.Ready

    private fun engineDir(base: File) = File(base, "jam-player/bundle")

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
    internal class MacPaths(val args: Array<String>, val helper: String)

    internal fun macPaths(bundle: File): MacPaths? {
        if (!System.getProperty("os.name").orEmpty().lowercase().contains("mac")) return null
        val app = File(bundle, "Frameworks/cef_server.app")
        val frameworks = File(app, "Contents/Frameworks")
        val framework = File(frameworks, "Chromium Embedded Framework.framework")
        val helper = File(frameworks, "jcef Helper.app/Contents/MacOS/jcef Helper")
        if (!framework.isDirectory || !helper.isFile) return null
        return MacPaths(
            arrayOf(
                "--framework-dir-path=${framework.absolutePath}",
                "--main-bundle-path=${app.absolutePath}",
                "--browser-subprocess-path=${helper.absolutePath}",
            ),
            helper.absolutePath,
        )
    }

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
            // The real reason the engine didn't come up. KCEF reports it through onError and can
            // then ask for a restart on top, so without keeping it the only thing left on screen
            // is "restart Hop", which is useless when the restart can't help.
            var failure: Throwable? = null
            runCatching {
                KCEF.init(
                    builder = {
                        installDir(engineDir(base))
                        macPaths(engineDir(base))?.let { m ->
                            addArgs(*m.args)
                            // The loader reads the startup args; Chromium itself reads its command
                            // line, which JCEF builds from the app handler's args.
                            appHandler(KCEF.AppHandler(m.args))
                            settings { browserSubProcessPath = m.helper }
                        }
                        progress {
                            onLocating { _status.value = Status.Locating }
                            onDownloading { p -> _status.value = Status.Downloading(p.toInt().coerceIn(0, 100)) }
                            onExtracting { _status.value = Status.Preparing }
                            onInstall { _status.value = Status.Preparing }
                            onInitializing { _status.value = Status.Preparing }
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
