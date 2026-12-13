package social.hop.ui.jam

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import dev.datlag.kcef.KCEF
import dev.datlag.kcef.KCEFBrowser
import dev.datlag.kcef.KCEFClient
import java.awt.Component
import javax.swing.JLayeredPane
import javax.swing.SwingUtilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.browser.CefMessageRouter
import org.cef.browser.CefRendering
import org.cef.callback.CefQueryCallback
import org.cef.handler.CefMessageRouterHandlerAdapter
import social.hop.jam.DesktopJamEngine
import social.hop.platform.DesktopWindow

/**
 * The Jam's YouTube player on the computer: [JamPlayerCore.PAGE] in Chromium (KCEF), served at
 * https://social.hop/jam so YouTube sees an origin, reporting through Chromium's message router.
 * Chromium draws in a native view, so (like the phone's web view) it is laid over the window at
 * the slot that shows the picture, and hidden otherwise (the sound goes on). Controls over the
 * picture are drawn by the slot itself ([carriesOverlays] false): the picture covers them while
 * it shows, and Esc leaves full screen.
 */
actual class JamPlayer : JamPlayerCore() {
    actual val carriesOverlays: Boolean = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var client: KCEFClient? = null
    private var browser: KCEFBrowser? = null
    private var router: CefMessageRouter? = null
    private var view: Component? = null
    private val claims = java.util.EnumMap<JamSlot, LayoutCoordinates>(JamSlot::class.java)

    init {
        state.onPicture = { arrange() }
    }

    /** Sets up the engine (downloading it the first time), then the page. */
    fun start() {
        DesktopJamEngine.ensure()
        scope.launch {
            DesktopJamEngine.status.first { it == DesktopJamEngine.Status.Ready || it is DesktopJamEngine.Status.Failed || it == DesktopJamEngine.Status.RestartNeeded }
            if (DesktopJamEngine.ready) runCatching { build() }.onFailure { System.err.println("hop: the Jam's player didn't start: $it") }
        }
    }

    private fun build() {
        val c = KCEF.newClientBlocking()
        val r = CefMessageRouter.create(CefMessageRouter.CefMessageRouterConfig("hopQuery", "hopQueryCancel"))
        r.addHandler(object : CefMessageRouterHandlerAdapter() {
            override fun onQuery(b: CefBrowser?, f: CefFrame?, id: Long, request: String?, persistent: Boolean, cb: CefQueryCallback?): Boolean {
                val msg = request ?: return false
                SwingUtilities.invokeLater { handle(msg) }
                cb?.success("")
                return true
            }
        }, true)
        c.addMessageRouter(r)
        JamPageServer.serve(c, URL, PAGE.replace("<body>", "<body>$SHIM"))
        val b = c.createBrowser(URL, CefRendering.DEFAULT, false)
        client = c
        router = r
        browser = b
        view = b.uiComponent.also { it.isVisible = false }
        attach()
    }

    /** A report from the page: "r", "s|state|pos|dur|id|load|asked" or "e|code|id". */
    private fun handle(msg: String) {
        val p = msg.split('|')
        when (p[0]) {
            "r" -> reportReady()
            "s" -> if (p.size >= 7) reportState(
                p[1].toIntOrNull() ?: -1, p[2].toDoubleOrNull() ?: 0.0, p[3].toDoubleOrNull() ?: 0.0, p[4],
                p[5].toIntOrNull() ?: 0, p[6] == "true",
            )
            "e" -> if (p.size >= 3) reportError(p[1].toIntOrNull() ?: 0, p[2])
        }
    }

    override fun evaluate(code: String) {
        browser?.executeJavaScript(code, URL, 0)
    }

    /** Into the app's window (once it exists), above Compose. */
    fun attach() {
        JamCover.onChange = { SwingUtilities.invokeLater { arrange() } }
        val v = view ?: return
        val frame = DesktopWindow.current ?: return
        if (v.parent === frame.layeredPane) return
        frame.layeredPane.add(v, JLayeredPane.PALETTE_LAYER)
        arrange()
    }

    actual fun claim(slot: JamSlot, c: LayoutCoordinates) {
        claims[slot] = c
        arrange()
    }

    actual fun release(slot: JamSlot) {
        if (claims.remove(slot) != null) arrange()
    }

    actual fun overlay(slot: JamSlot, parent: CompositionContext, content: (@Composable () -> Unit)?) {}

    private fun arrange() {
        val v = view ?: return
        val frame = DesktopWindow.current ?: return
        val top = JamSlot.entries.reversed().firstOrNull { s -> claims[s]?.isAttached == true }
        val c = top?.let { claims.getValue(it) }
        val r = c?.boundsInWindow()
        if (r == null || r.width <= 0f || r.height <= 0f || JamCover.covered || !state.showsPicture(state.videoId)) {
            v.isVisible = false
            return
        }
        // Compose measures in device pixels; Swing in points.
        val scale = frame.graphicsConfiguration?.defaultTransform?.scaleX ?: 1.0
        val at = SwingUtilities.convertPoint(frame.contentPane, (r.left / scale).toInt(), (r.top / scale).toInt(), frame.layeredPane)
        v.setBounds(at.x, at.y, (r.width / scale).toInt(), (r.height / scale).toInt())
        v.isVisible = true
        frame.layeredPane.revalidate()
    }

    /** The Jam is over: the player goes for good. */
    fun destroy() {
        JamCover.onChange = null
        scope.cancel()
        view?.let { v -> v.parent?.remove(v) }
        browser?.let { b -> runCatching { b.dispose() } }
        router?.let { r ->
            client?.let { runCatching { it.removeMessageRouter(r) } }
            runCatching { r.dispose() }
        }
        state.onPicture = null
        claims.clear()
        view = null
        browser = null
        router = null
        client = null
        forgetLoaded()
    }

    private companion object {
        const val URL = "https://social.hop/jam"

        /** The page reports through `HopJam`, as on Android; here that's Chromium's message router. */
        const val SHIM = "<script>window.HopJam={" +
            "ready:function(){hopQuery({request:'r'})}," +
            "state:function(s,p,d,i,l,a){hopQuery({request:'s|'+s+'|'+p+'|'+d+'|'+i+'|'+l+'|'+a})}," +
            "error:function(c,i){hopQuery({request:'e|'+c+'|'+i})}};</script>"
    }
}
