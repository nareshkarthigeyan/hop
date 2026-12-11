package social.hop.platform

import java.io.File

/**
 * How the desktop app quits or restarts itself; the app's main() sets [onRestart]. Signing out
 * is two-step, after Swaroop's desktop app (#18): [markSignOut] leaves a marker, and the next
 * start calls [applyPendingSignOut] before anything opens the data folder (the running core
 * holds its files open, so they can't be removed safely while it runs).
 */
object DesktopExit {
    @Volatile var onRestart: () -> Unit = { kotlin.system.exitProcess(0) }

    fun restart() = onRestart()

    private const val MARKER = ".sign-out"

    fun markSignOut(dataDir: File) {
        dataDir.mkdirs()
        File(dataDir, MARKER).writeText("sign out")
    }

    /** Wipes [dataDir]'s contents if a sign-out is pending; true if it did. Only ever inside [dataDir]. */
    fun applyPendingSignOut(dataDir: File): Boolean {
        val marker = File(dataDir, MARKER)
        if (!marker.isFile) return false
        dataDir.listFiles()?.filter { it.name != MARKER }?.forEach { runCatching { it.deleteRecursively() } }
        marker.delete()
        return true
    }
}
