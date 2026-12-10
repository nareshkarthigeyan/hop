package social.hop.ui.jam

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Handler
import android.os.Looper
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

/** What the page reports about the YouTube player. */
@Stable
class JamPlayerState {
    var ready by mutableStateOf(false)
    /** YT.PlayerState: -1 unstarted, 0 ended, 1 playing, 2 paused, 3 buffering, 5 cued. */
    var state by mutableIntStateOf(-1)
    var position by mutableFloatStateOf(0f)
    var duration by mutableFloatStateOf(0f)
    var videoId by mutableStateOf("")
    /** (YouTube error code, video id), e.g. 101/150 when the owner doesn't allow embedding. */
    var error by mutableStateOf<Pair<Int, String>?>(null)
}

/**
 * Where the player's picture may go, highest priority last: the mini-player's thumbnail, the
 * Jam screen's video area, Zen's big player, and the picture-in-picture window.
 */
enum class JamSlot { Mini, Screen, Zen, Pip }

/**
 * The Jam's one YouTube player, for as long as I'm in the Jam. A web view's video shows no
 * picture inside Compose, so (like the inline player, ui/video) the web view is a classic view
 * over the activity's content: laid over whichever [JamSlot] is showing (the highest one wins),
 * parked invisible otherwise (the Jam screen's music mode: the sound goes on). It follows the
 * shared state ([sync]); nothing in the page can be touched.
 *
 * While the app is not visible (home, another app, screen off) it is [suspend]ed: paused here
 * only, never for the room. YouTube's embedded player may not play while nobody can see it, so
 * the way to keep watching outside the app is picture-in-picture ([JamSlot.Pip]).
 */
class JamPlayer(private val anchor: View) {
    val state = JamPlayerState()
    private val content: FrameLayout? = anchor.rootView.findViewById(android.R.id.content)
    private var web: WebView? = null
    private var holder: FrameLayout? = null
    private var loaded: String? = null
    private var endedFor: Int? = null
    private var failedFor: Int? = null

    fun attach() {
        val frame = content ?: return
        val w = create(anchor.context, state)
        val h = object : FrameLayout(anchor.context) {
            // The page never gets a touch.
            override fun onInterceptTouchEvent(ev: MotionEvent) = true
            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(event: MotionEvent) = visibleArea
        }.apply {
            addView(w, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        frame.addView(h, FrameLayout.LayoutParams(PARKED, PARKED))
        web = w
        holder = h
        park()
    }

    private var visibleArea = false
    private val claims = java.util.EnumMap<JamSlot, LayoutCoordinates>(JamSlot::class.java)

    /** [slot] shows the picture at [c] (call again whenever it moves). */
    fun claim(slot: JamSlot, c: LayoutCoordinates) {
        claims[slot] = c
        arrange()
    }

    /** [slot] no longer shows the picture. */
    fun release(slot: JamSlot) {
        if (claims.remove(slot) != null) arrange()
    }

    private fun arrange() {
        val top = JamSlot.entries.reversed().firstOrNull { s -> claims[s]?.isAttached == true }
        if (top == null) park() else place(claims.getValue(top))
    }

    /** Not on screen: paused here (not for the room) until [resume]. */
    var suspended = false
        private set

    fun suspend() {
        if (suspended) return
        suspended = true
        js("player.pauseVideo()")
    }

    fun resume() {
        suspended = false
    }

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
        if (lp.width != size.width || lp.height != size.height) {
            lp.width = size.width.coerceAtLeast(PARKED)
            lp.height = size.height.coerceAtLeast(PARKED)
            h.layoutParams = lp
        }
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
    }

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
    }

    fun detach() {
        holder?.let { content?.removeView(it) }
        web?.let(::release)
        holder = null
        web = null
        loaded = null
    }

    private fun js(code: String) {
        web?.evaluateJavascript("if(window.player&&player.getPlayerState){$code}", null)
    }

    /**
     * Brings the player onto the shared timeline: the right video, playing or paused like the
     * room, and within [social.hop.data.model.JamLimits.DRIFT_MS] of where it should be.
     * [send] reports the end of a track (and, for the host, a video that can't play here).
     */
    fun sync(j: Jam?, now: Long, send: (JamCommand) -> Unit, onUnplayable: (String) -> Unit) {
        if (!state.ready) return
        if (suspended) {
            if (state.state == 1 || state.state == 3) js("player.pauseVideo()")
            return
        }
        val t = j?.currentTrack
        if (t == null) {
            if (state.state == 1 || state.state == 3) js("player.pauseVideo()")
            return
        }
        val expected = JamClock.expected(j.positionMs, j.atMs, j.playing, now, t.durationMs)
        if (loaded != t.videoId) {
            loaded = t.videoId
            endedFor = null
            val s = expected / 1000.0
            js(if (j.playing) "player.loadVideoById({videoId:'${t.videoId}',startSeconds:$s})" else "player.cueVideoById({videoId:'${t.videoId}',startSeconds:$s})")
            return
        }
        state.error?.let { (code, id) ->
            if (id == t.videoId && failedFor != t.id) {
                failedFor = t.id
                onUnplayable(if (code == 101 || code == 150) "“${t.title}” can't be played outside YouTube" else "Couldn't play “${t.title}”")
                if (j.amHost) send(JamCommand.Ended(t.id))
            }
            if (id == t.videoId) return
        }
        if (state.videoId.isNotEmpty() && state.videoId != t.videoId) return // still switching
        when {
            state.state == 0 -> {
                if (endedFor != t.id) {
                    endedFor = t.id
                    send(JamCommand.Ended(t.id))
                }
                return
            }
            j.playing && (state.state == 2 || state.state == 5 || state.state == -1) -> js("player.playVideo()")
            !j.playing && (state.state == 1 || state.state == 3) -> js("player.pauseVideo()")
        }
        if (state.state == 3) return
        JamClock.correction((state.position * 1000).toLong(), expected)?.let { at ->
            js("player.seekTo(${at / 1000.0},true)")
        }
    }

    private companion object {
        const val PARKED = 2
        val main = Handler(Looper.getMainLooper())

        /** Called from the page (on a web view thread): numbers and ids only. */
        class Bridge(private val state: JamPlayerState) {
            @JavascriptInterface
            fun ready() {
                main.post { state.ready = true }
            }

            @JavascriptInterface
            fun state(s: Int, pos: Double, dur: Double, id: String) {
                val clean = id.takeIf { social.hop.jam.JamLinks.isVideoId(it) }.orEmpty()
                main.post {
                    state.state = s
                    state.position = pos.toFloat()
                    if (dur > 0) state.duration = dur.toFloat()
                    if (clean.isNotEmpty() && clean != state.videoId) {
                        state.videoId = clean
                        state.error = null
                    }
                }
            }

            @JavascriptInterface
            fun error(code: Int, id: String) {
                main.post { state.error = code to id }
            }
        }

        @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
        fun create(context: Context, state: JamPlayerState): WebView = WebView(context).apply {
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
            addJavascriptInterface(Bridge(state), "HopJam")
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) = request.deny()
                override fun getDefaultVideoPoster() = null
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.isForMainFrame
            }
            loadDataWithBaseURL("https://social.hop/", PAGE, "text/html", "utf-8", null)
        }

        fun release(web: WebView) {
            web.removeJavascriptInterface("HopJam")
            web.stopLoading()
            web.loadUrl("about:blank")
            web.onPause()
            web.removeAllViews()
            web.destroy()
        }

        // Video ids reach the page only after JamLinks.isVideoId (letters, digits, - and _).
        const val PAGE = """<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#p,iframe{border:0;width:100%;height:100%}</style></head>
<body><div id="p"></div>
<script>
var player;
function vid(){try{return (player.getVideoData&&player.getVideoData().video_id)||''}catch(e){return ''}}
function report(){try{HopJam.state(player.getPlayerState(),player.getCurrentTime()||0,player.getDuration()||0,vid())}catch(e){}}
function onYouTubeIframeAPIReady(){
 player=new YT.Player('p',{host:'https://www.youtube-nocookie.com',
  playerVars:{autoplay:0,controls:0,playsinline:1,rel:0,iv_load_policy:3,fs:0,disablekb:1,modestbranding:1},
  events:{onReady:function(){HopJam.ready();setInterval(report,400)},
          onStateChange:report,
          onError:function(e){HopJam.error(e.data,vid())}}});
}
</script>
<script src="https://www.youtube.com/iframe_api"></script>
</body></html>"""
    }
}
