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
        // First launch: the app fetches the player in the background, then a Jam starts it.
        DesktopJamEngine.prefetch()
        val fetchUntil = System.currentTimeMillis() + 600_000
        while (!DesktopJamEngine.installed() && System.currentTimeMillis() < fetchUntil) Thread.sleep(1_000)
        println("hop/jam fetched: ${DesktopJamEngine.installed()}")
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
        // As the Jam loads it: its own page at https://social.hop/jam, YouTube's player API inside.
        val html = "<html><body><div id=p></div><script src='https://www.youtube.com/iframe_api'></script>" +
            "<script>function onYouTubeIframeAPIReady(){window.pl=new YT.Player('p',{videoId:'M7lc1UVf-VE',playerVars:{autoplay:1},events:{onReady:function(e){window.rdy=1;e.target.unMute();e.target.playVideo()},onError:function(e){window.err=e.data}}})}</script></body></html>"
        social.hop.ui.jam.JamPageServer.serve(client, "https://social.hop/jam", html)
        val browser = client.createBrowser("https://social.hop/jam", org.cef.browser.CefRendering.DEFAULT, false)
        val frame = javax.swing.JFrame("hop engine check")
        javax.swing.SwingUtilities.invokeAndWait {
            // As the app parks it when no picture should show: full size, outside the window.
            // As the app keeps it until the picture shows, and in Audio mode: hidden.
            browser.uiComponent.isVisible = false
            frame.contentPane.add(browser.uiComponent)
            frame.setSize(640, 400)
            frame.isVisible = true
        }
        var title: String? = null
        val until = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < until) {
            Thread.sleep(2_000)
            title = runCatching {
                runBlocking { withTimeout(5_000) { browser.evaluateJavaScript("return (window.pl && pl.getPlayerState ? 'state ' + pl.getPlayerState() + ' at ' + Math.floor(pl.getCurrentTime()) : 'loading') + ' ready=' + window.rdy + ' err=' + window.err + ' muted=' + pl.isMuted() + ' at=' + location.href + ' origin=' + location.origin") } }
            }.getOrNull()
            println("hop/jam page: $title")
            if (title?.let { Regex("state 1 at [2-9]").containsMatchIn(it) } == true) break
        }
        javax.swing.SwingUtilities.invokeAndWait { frame.dispose() }
        browser.dispose()
        check(title?.let { Regex("state 1 at [2-9]").containsMatchIn(it) } == true) { "the embed didn't come up: $title" }
        DesktopJamEngine.shutdown()
    }
}
