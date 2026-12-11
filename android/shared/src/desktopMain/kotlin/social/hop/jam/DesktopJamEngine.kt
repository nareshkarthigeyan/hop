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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false

    val ready: Boolean get() = _status.value == Status.Ready

    /** Already downloaded: starting it needs no download (and no progress worth showing). */
    fun installed(): Boolean = baseDir?.let { File(it, "jam-player/bundle").isDirectory && File(it, "jam-player/bundle").list()?.isNotEmpty() == true } == true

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
            runCatching {
                KCEF.init(
                    builder = {
                        installDir(File(base, "jam-player/bundle"))
                        progress {
                            onLocating { _status.value = Status.Locating }
                            onDownloading { p -> _status.value = Status.Downloading(p.toInt().coerceIn(0, 100)) }
                            onExtracting { _status.value = Status.Preparing }
                            onInstall { _status.value = Status.Preparing }
                            onInitializing { _status.value = Status.Preparing }
                            onInitialized { _status.value = Status.Ready }
                        }
                        settings {
                            cachePath = File(base, "jam-player/cache").absolutePath
                        }
                    },
                    onError = { e -> _status.value = Status.Failed(e?.message ?: "Couldn't set up the video player.") },
                    onRestartRequired = { _status.value = Status.RestartNeeded },
                )
            }.onFailure { e -> _status.value = Status.Failed(e.message ?: "Couldn't set up the video player.") }
        }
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
