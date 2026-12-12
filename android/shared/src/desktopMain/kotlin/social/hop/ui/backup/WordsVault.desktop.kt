package social.hop.ui.backup

import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import social.hop.platform.PlatformActivity
import social.hop.platform.PlatformContext

/** No password manager hook on the desktop yet: the clipboard, cleared after a minute. */
actual object WordsVault {
    actual enum class Outcome { Saved, Cancelled, Failed }

    actual val available: Boolean get() = false

    actual suspend fun save(activity: PlatformActivity, handle: String, words: List<String>): Outcome = Outcome.Failed

    actual suspend fun load(activity: PlatformActivity): String? = null

    actual fun copy(context: PlatformContext, words: List<String>, clearAfterMs: Long) {
        val text = words.joinToString(" ")
        runCatching {
            val clipboard = Toolkit.getDefaultToolkit().systemClipboard
            clipboard.setContents(StringSelection(text), null)
            Thread {
                Thread.sleep(clearAfterMs)
                runCatching {
                    if (clipboard.getData(DataFlavor.stringFlavor) == text) clipboard.setContents(StringSelection(""), null)
                }
            }.apply { isDaemon = true }.start()
        }
    }
}
