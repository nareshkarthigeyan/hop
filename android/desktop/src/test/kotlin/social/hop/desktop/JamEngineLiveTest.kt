package social.hop.desktop

import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import social.hop.jam.DesktopJamEngine

/** The real engine starts on this machine (only with -Phop.engineLive=<Hop's folder>). */
class JamEngineLiveTest {
    @Test
    fun chromiumStarts() {
        val dir = System.getProperty("hop.engineLive")
        assumeTrue(!dir.isNullOrBlank())
        DesktopJamEngine.enabled = true
        DesktopJamEngine.baseDir = File(dir!!)
        DesktopJamEngine.ensure()
        val s = runBlocking {
            withTimeout(600_000) {
                DesktopJamEngine.status.first {
                    it == DesktopJamEngine.Status.Ready || it is DesktopJamEngine.Status.Failed || it == DesktopJamEngine.Status.RestartNeeded
                }
            }
        }
        println("hop/jam engine: $s")
        check(s == DesktopJamEngine.Status.Ready) { "engine: $s" }
        // A real page in a real window, and its script answering: what the Jam's player needs.
        val client = dev.datlag.kcef.KCEF.newClientBlocking()
        val browser = client.createBrowser(
            "https://www.youtube.com/embed/jNQXAC9IVRw", org.cef.browser.CefRendering.DEFAULT, false,
        )
        val frame = javax.swing.JFrame("hop engine check")
        javax.swing.SwingUtilities.invokeAndWait {
            frame.contentPane.add(browser.uiComponent)
            frame.setSize(640, 400)
            frame.isVisible = true
        }
        var title: String? = null
        val until = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < until) {
            Thread.sleep(2_000)
            title = runCatching {
                runBlocking { withTimeout(5_000) { browser.evaluateJavaScript("return document.title + ' | ' + !!document.querySelector('video')") } }
            }.getOrNull()
            println("hop/jam page: $title")
            if (title?.contains("true") == true) break
        }
        javax.swing.SwingUtilities.invokeAndWait { frame.dispose() }
        browser.dispose()
        check(title?.contains("true") == true) { "the embed didn't come up: $title" }
        DesktopJamEngine.shutdown()
    }
}
