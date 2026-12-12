package social.hop.ui.jam

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Color as AndroidColor
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.positionInWindow
import social.hop.data.model.Jam
import social.hop.data.model.JamCommand
import social.hop.jam.JamClock

/**
 * The player's web view. With [keepAlive] it tells the page it is visible whatever the window
 * does, so the video goes on with the screen off or the activity gone (the page would
 * otherwise be hidden, and its media suspended).
 */
class JamWebView(context: Context) : WebView(context) {
    var keepAlive = false

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(if (keepAlive) View.VISIBLE else visibility)
    }

    /** After a move between windows: visible again for the page. */
    fun forceVisible() {
        super.onWindowVisibilityChanged(View.VISIBLE)
    }
}


/**
 * The Jam's one YouTube player, for as long as I'm in the Jam. A web view's video shows no
 * picture inside Compose, so (like the inline player, ui/video) the web view is a classic view
 * over the activity's content: laid over whichever [JamSlot] is showing (the highest one wins),
 * parked invisible otherwise (the Jam screen's music mode: the sound goes on). It follows the
 * shared state ([sync]); nothing in the page can be touched.
 *
 * It outlives the activity: [social.hop.jam.JamPlayback] owns it, and each MainActivity lends it
 * its content view while it exists ([attachTo], [detachFrom]). The web view is built on the
 * application context, so the activity going away (swiped from Recents) doesn't take it along.
 *
 * Where background play is off (the Google Play build, or the setting), the player is
 * [suspend]ed while the app is not visible: paused here only, never for the room. YouTube's
 * embedded player may not play while nobody can see it, so there the way to keep watching
 * outside the app is picture-in-picture ([JamSlot.Pip]). Elsewhere it plays on like a music
 * app ([keepAlive]), with [social.hop.jam.JamPlaybackService] in the foreground.
 */
actual class JamPlayer(context: Context) : JamPlayerCore() {
    actual val carriesOverlays: Boolean = true
    private val base = MutableContextWrapper(context.applicationContext)
    private var content: FrameLayout? = null
    private var web: JamWebView? = null
    private var holder: FrameLayout? = null

    init {
        val w = create(base, this)
        val h = object : FrameLayout(base) {
            // The page never gets a touch; the slot's controls ([overlay]) do, while it shows.
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                if (!visibleArea) return false
                overlayView?.takeIf { it.parent === this && shownOverlay.value != null }?.dispatchTouchEvent(ev)
                return true
            }
        }.apply {
            addView(w, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        w.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        state.onPicture = { if (visibleArea) reveal() }
        h.layoutParams = FrameLayout.LayoutParams(PARKED, PARKED)
        web = w
        holder = h
    }

    /**
     * Plays on while the app can't be seen (screen off, another app, no activity at all): the
     * page is told it is still visible. Off where background play isn't allowed.
     */
    var keepAlive: Boolean
        get() = web?.keepAlive == true
        set(v) {
            val w = web ?: return
            if (w.keepAlive == v) return
            w.keepAlive = v
            if (v) {
                w.onResume()
                w.resumeTimers()
                w.forceVisible()
            }
        }

    /** Lays the player into [view]'s activity (its content view); it leaves the one it was in. */
    fun attachTo(view: View) {
        val frame = view.rootView.findViewById<FrameLayout>(android.R.id.content) ?: return
        val h = holder ?: return
        if (content === frame && h.parent === frame) return
        moving()
        (h.parent as? android.view.ViewGroup)?.removeView(h)
        parking?.release()
        parking = null
        claims.clear()
        dropOverlays()
        base.baseContext = view.context
        content?.removeOnLayoutChangeListener(relayout)
        content = frame
        frame.addView(h, FrameLayout.LayoutParams(PARKED, PARKED))
        frame.addOnLayoutChangeListener(relayout)
        park()
        if (keepAlive) web?.forceVisible()
    }

    /** [view]'s activity is going away: the player leaves it, and plays on without a window. */
    fun detachFrom(view: View) {
        if (base.baseContext !== view.context) return
        moving()
        holder?.let { h -> (h.parent as? android.view.ViewGroup)?.removeView(h) }
        claims.clear()
        dropOverlays()
        content?.removeOnLayoutChangeListener(relayout)
        content = null
        base.baseContext = view.context.applicationContext
        park()
        if (keepAlive) parkInWindow()
    }

    /** The parking window while no activity has the player ([JamParking]). */
    private var parking: JamParking? = null

    /** Background play with no activity: into a window of its own, so the video (and its sound) goes on. */
    private fun parkInWindow() {
        val h = holder ?: return
        val p = parking ?: JamParking(base.applicationContext).also { parking = it }
        val f = p.frame()
        if (f == null) {
            parking = null
            web?.forceVisible()
            return
        }
        (h.parent as? android.view.ViewGroup)?.removeView(h)
        h.translationX = 0f
        h.translationY = 0f
        h.clipBounds = null
        h.alpha = 1f
        f.addView(h, FrameLayout.LayoutParams(JamParking.WIDTH, JamParking.HEIGHT))
        web?.forceVisible()
    }

    /**
     * The window changed size (into or out of picture-in-picture, rotation): lay the player out
     * again once the slots have their new places. Leaving picture-in-picture otherwise left it
     * at the small window's size.
     */
    private val relayout = View.OnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
        if (r - l != or - ol || b - t != ob - ot) v.post { arrange() }
    }

    private var visibleArea = false
    private val claims = java.util.EnumMap<JamSlot, LayoutCoordinates>(JamSlot::class.java)

    /** [slot] shows the picture at [c] (call again whenever it moves). */
    actual fun claim(slot: JamSlot, c: LayoutCoordinates) {
        claims[slot] = c
        arrange()
    }

    /** [slot] no longer shows the picture. */
    actual fun release(slot: JamSlot) {
        if (claims.remove(slot) != null) arrange()
    }

    private fun arrange() {
        val top = JamSlot.entries.reversed().firstOrNull { s -> claims[s]?.isAttached == true }
        showOverlay(top?.let { overlays[it] })
        if (top == null) park() else place(claims.getValue(top))
    }

    // ---- Controls over the picture ----

    /**
     * Compose controls drawn over the picture while [slot] shows it (the full-screen button, the
     * full-screen controls). A web view's picture covers anything Compose draws under it, so they
     * live in a view of their own above the web view, in the same holder: they move with it.
     */
    private class Overlay(val parent: androidx.compose.runtime.CompositionContext, val content: @androidx.compose.runtime.Composable () -> Unit)

    private val overlays = java.util.EnumMap<JamSlot, Overlay>(JamSlot::class.java)
    /** The view the shown slot's controls are composed in, and the composition it belongs to. */
    private var overlayView: androidx.compose.ui.platform.ComposeView? = null
    private var overlayViewParent: androidx.compose.runtime.CompositionContext? = null
    private val shownOverlay = mutableStateOf<(@androidx.compose.runtime.Composable () -> Unit)?>(null)

    /** [content] over the picture while [slot] shows it, composed as part of [parent]; null takes it away. */
    actual fun overlay(slot: JamSlot, parent: androidx.compose.runtime.CompositionContext, content: (@androidx.compose.runtime.Composable () -> Unit)?) {
        if (content == null) {
            if (overlays.remove(slot) == null) return
        } else {
            overlays[slot] = Overlay(parent, content)
        }
        arrange()
    }

    private fun showOverlay(o: Overlay?) {
        shownOverlay.value = o?.content
        val h = holder ?: return
        // Only inside an activity (its lifecycle runs the composition), never in the parking window.
        if (o == null || h.parent !== this.content) return
        // Each slot's controls belong to the composition that placed them: a view of its own
        // for each (one composed under a slot that has gone would never update again).
        if (overlayViewParent !== o.parent) removeOverlayView()
        if (overlayView?.parent === h) return
        val v = overlayView ?: androidx.compose.ui.platform.ComposeView(h.context).apply {
            setParentCompositionContext(o.parent)
            setContent { shownOverlay.value?.invoke() }
        }.also {
            overlayView = it
            overlayViewParent = o.parent
        }
        h.addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private fun removeOverlayView() {
        overlayView?.let { v ->
            (v.parent as? android.view.ViewGroup)?.removeView(v)
            v.disposeComposition()
        }
        overlayView = null
        overlayViewParent = null
    }

    private fun dropOverlays() {
        overlays.clear()
        shownOverlay.value = null
        removeOverlayView()
    }

    override fun monotonicMs(): Long = SystemClock.elapsedRealtime()

    /** Lays the video over [c]. */
    private fun place(c: LayoutCoordinates) {
        val h = holder ?: return
        val frame = content ?: return
        val pos = c.positionInWindow()
        val size = c.size
        val visible = c.boundsInWindow()
        val at = IntArray(2)
        frame.getLocationInWindow(at)
        val lp = h.layoutParams
        val w = size.width.coerceAtLeast(PARKED)
        val ht = size.height.coerceAtLeast(PARKED)
        if (lp.width != w || lp.height != ht) {
            lp.width = w
            lp.height = ht
            h.layoutParams = lp
        }
        // A layout asked for in the middle of one (a window resize, as when leaving picture-in-
        // picture) can be dropped, which left the player at the small window's size: ask again.
        if (h.width != w || h.height != ht) h.post { h.requestLayout() }
        h.translationX = pos.x - at[0]
        h.translationY = pos.y - at[1]
        if (visible.width <= 0f || visible.height <= 0f) {
            park()
            return
        }
        h.clipBounds = android.graphics.Rect(
            (visible.left - pos.x).toInt(), (visible.top - pos.y).toInt(),
            (visible.right - pos.x).toInt(), (visible.bottom - pos.y).toInt(),
        )
        h.alpha = 1f
        visibleArea = true
        reveal()
    }

    /**
     * The picture shows once the current video has played a frame; until then the web view is
     * see-through, so the slot's thumbnail (drawn under it) shows instead of black. It fades in
     * over the thumbnail: a crossfade.
     */
    private fun reveal() {
        val w = web ?: return
        val on = state.showsPicture(state.videoId)
        if (on == revealed) return
        revealed = on
        w.animate().cancel()
        if (on) w.animate().alpha(1f).setDuration(REVEAL_MS).start() else w.alpha = 0f
    }

    private var revealed: Boolean? = null

    /** No picture: a tiny, transparent player. */
    private fun park() {
        val h = holder ?: return
        val lp = h.layoutParams
        if (lp.width != PARKED || lp.height != PARKED) {
            lp.width = PARKED
            lp.height = PARKED
            h.layoutParams = lp
        }
        h.clipBounds = null
        h.translationX = 0f
        h.translationY = 0f
        h.alpha = 0f
        visibleArea = false
        shownOverlay.value = null
    }

    /** The Jam is over: the player goes for good. */
    fun destroy() {
        holder?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        parking?.release()
        parking = null
        dropOverlays()
        state.onPicture = null
        content?.removeOnLayoutChangeListener(relayout)
        web?.let(::release)
        holder = null
        web = null
        content = null
        forgetLoaded()
        claims.clear()
    }

    override fun evaluate(code: String) {
        web?.evaluateJavascript(code, null)
    }

    private companion object {
        const val PARKED = 2
        const val REVEAL_MS = 260L
        val main = Handler(Looper.getMainLooper())

        /** Called from the page (on a web view thread): numbers and ids only. */
        class Bridge(private val player: JamPlayerCore) {
            @JavascriptInterface
            fun ready() {
                main.post { player.reportReady() }
            }

            @JavascriptInterface
            fun state(s: Int, pos: Double, dur: Double, id: String, load: Int, asked: Boolean) {
                main.post { player.reportState(s, pos, dur, id, load, asked) }
            }

            @JavascriptInterface
            fun error(code: Int, id: String) {
                main.post { player.reportError(code, id) }
            }
        }

        @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
        fun create(context: Context, player: JamPlayerCore): JamWebView = JamWebView(context).apply {
            setBackgroundColor(AndroidColor.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setGeolocationEnabled(false)
            settings.setSupportMultipleWindows(false)
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            addJavascriptInterface(Bridge(player), "HopJam")
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) = request.deny()
                override fun getDefaultVideoPoster() = null
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.isForMainFrame
            }
            loadDataWithBaseURL("https://social.hop/", JamPlayerCore.PAGE, "text/html", "utf-8", null)
        }

        fun release(web: WebView) {
            web.removeJavascriptInterface("HopJam")
            web.stopLoading()
            web.loadUrl("about:blank")
            web.onPause()
            web.removeAllViews()
            web.destroy()
        }

    }
}
