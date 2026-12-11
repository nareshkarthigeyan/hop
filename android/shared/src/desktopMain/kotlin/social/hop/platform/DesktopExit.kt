package social.hop.platform

/** How the desktop app quits or restarts itself; the app's main() sets [onRestart]. */
object DesktopExit {
    @Volatile var onRestart: () -> Unit = { kotlin.system.exitProcess(0) }

    fun restart() = onRestart()
}
