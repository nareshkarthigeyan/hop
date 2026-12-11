package social.hop.ui.video

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import kotlin.math.abs
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import social.hop.links.LinkKind
import social.hop.ui.components.HopIcons
import social.hop.ui.components.ThinSpinner
import social.hop.ui.theme.HopTheme

/** The one video playing in place; starting another stops this one. Holds the playing card's key. */
object InlinePlayback {
    val current = MutableStateFlow<String?>(null)
}

/** What the page reports about the player, updated a few times a second. */
@Stable
class InlinePlayerState {
    var ready by mutableStateOf(false)
    var playing by mutableStateOf(false)
    var buffering by mutableStateOf(true)
    var ended by mutableStateOf(false)
    var muted by mutableStateOf(false)
    var position by mutableFloatStateOf(0f)
    var duration by mutableFloatStateOf(0f)
    var loaded by mutableFloatStateOf(0f)
    /** YouTube's error code, e.g. 101/150 when the owner doesn't allow embedding. */
    var error by mutableStateOf<Int?>(null)

    // YT.PlayerState: -1 unstarted, 0 ended, 1 playing, 2 paused, 3 buffering, 5 cued.
    internal fun update(state: Int, pos: Float, dur: Float, frac: Float, isMuted: Boolean) {
        ready = true
        playing = state == 1
        buffering = state == 3 || state == -1
        ended = state == 0
        position = pos
        if (dur > 0f) duration = dur
        loaded = frac.coerceIn(0f, 1f)
        muted = isMuted
    }
}

/** m:ss or h:mm:ss. */
internal fun clock(seconds: Float): String {
    val t = seconds.toInt().coerceAtLeast(0)
    val h = t / 3600
    val m = (t % 3600) / 60
    val s = t % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/**
 * A YouTube video playing in place, inside its card, with Hop's own controls: tap to show or hide
 * them, play and pause, a seek bar, double-tap either side to skip 10 seconds, mute, and fullscreen,
 * which hands the video to the Watch screen at the same moment ([onFullscreen] gets the second).
 *
 * The player is YouTube's privacy-enhanced embed with its own controls turned off. A web view's video
 * shows no picture (sound only) inside the app's Compose screens, so the web view is a classic view
 * laid over this card in the activity (see [VideoOverlay]) and follows it as the list scrolls. Hop's
 * controls sit over the web view and take every touch, so nothing in the page can navigate away.
 */
@Composable
fun InlineYouTube(kind: LinkKind.YouTubeVideo, modifier: Modifier, onFullscreen: (Int) -> Unit, onOpenInYouTube: () -> Unit) {
    val state = remember(kind.id) { InlinePlayerState() }
    val view = LocalView.current
    val parent = rememberCompositionContext()
    val fullscreen by rememberUpdatedState(onFullscreen)
    val openYouTube by rememberUpdatedState(onOpenInYouTube)
    val overlay = remember(kind.id, view) { VideoOverlay(view, kind, state) }
    DisposableEffect(overlay) {
        overlay.attach(parent) { js -> PlayerControls(state, js, { at -> fullscreen(at) }, { openYouTube() }) }
        onDispose { overlay.detach() }
    }

    // Leaving the app pauses the video; it doesn't play on in the background.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, overlay) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_PAUSE) overlay.js("player.pauseVideo()") }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    Box(modifier.background(HopTheme.colors.stage).onGloballyPositioned { overlay.place(it) }.testTag("youtube-inline"))
}

/** Hop's controls over the playing video. [js] runs a statement against the page's `player`. */
@Composable
private fun PlayerControls(state: InlinePlayerState, js: (String) -> Unit, onFullscreen: (Int) -> Unit, onOpenInYouTube: () -> Unit) {
    var chrome by remember { mutableStateOf(true) }
    var poke by remember { mutableStateOf(0) }
    // Controls fade out a few seconds after the last touch while the video plays.
    LaunchedEffect(chrome, poke, state.playing) {
        if (chrome && state.playing) {
            delay(3000)
            chrome = false
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = constraints.maxWidth.toFloat()
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { chrome = !chrome; poke++ },
                        onDoubleTap = { o ->
                            val skip = if (o.x < width / 2) -10 else 10
                            js("player.seekTo(Math.max(0,player.getCurrentTime()+($skip)),true)")
                            chrome = true
                            poke++
                        },
                    )
                }
                .semantics { contentDescription = "Video controls" },
        )

        val err = state.error
        if (err != null) {
            Column(Modifier.fillMaxSize().background(HopTheme.colors.stage).padding(16.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    if (err == 101 || err == 150) "This video can't play outside YouTube." else "This video can't play right now.",
                    style = HopTheme.type.callout, color = HopTheme.colors.onStage,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Open in YouTube", style = HopTheme.type.label, color = HopTheme.colors.onStage,
                    modifier = Modifier.background(HopTheme.colors.onStage.copy(alpha = 0.18f), CircleShape).clickable(onClick = onOpenInYouTube)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
            return@BoxWithConstraints
        }

        if (state.buffering && !chrome) Box(Modifier.align(Alignment.Center)) { ThinSpinner(28.dp, HopTheme.colors.onStage) }

        AnimatedVisibility(chrome || !state.playing, Modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().background(HopTheme.colors.stage.copy(alpha = 0.32f))) {
                // Centre: play, pause or replay.
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(56.dp)
                        .background(HopTheme.colors.stage.copy(alpha = 0.55f), CircleShape)
                        .clickable {
                            when {
                                state.ended -> js("player.seekTo(0,true);player.playVideo()")
                                state.playing -> js("player.pauseVideo()")
                                else -> js("player.playVideo()")
                            }
                            poke++
                        }
                        .semantics { contentDescription = if (state.playing) "Pause" else "Play" }
                        .testTag("youtube-toggle"),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        !state.ready -> ThinSpinner(24.dp, HopTheme.colors.onStage)
                        state.ended -> Icon(HopIcons.Replay, null, Modifier.size(26.dp), tint = HopTheme.colors.onStage)
                        state.playing -> Icon(HopIcons.Pause, null, Modifier.size(26.dp), tint = HopTheme.colors.onStage)
                        else -> Icon(HopIcons.Play, null, Modifier.size(26.dp).padding(start = 2.dp), tint = HopTheme.colors.onStage)
                    }
                }

                // Bottom: seek bar, time, mute, fullscreen.
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
                    SeekBar(state, onSeek = { s -> js("player.seekTo($s,true)"); state.position = s; poke++ })
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "${clock(state.position)} / ${clock(state.duration)}",
                            style = HopTheme.type.caption.copy(fontWeight = FontWeight.Medium), color = HopTheme.colors.onStage,
                        )
                        Spacer(Modifier.weight(1f))
                        PlayerButton(if (state.muted) HopIcons.Muted else HopIcons.Speaker, if (state.muted) "Unmute" else "Mute", "youtube-mute") {
                            js(if (state.muted) "player.unMute()" else "player.mute()")
                            state.muted = !state.muted
                            poke++
                        }
                        PlayerButton(HopIcons.Fullscreen, "Full screen", "youtube-fullscreen") {
                            js("player.pauseVideo()")
                            onFullscreen(state.position.toInt())
                        }
                    }
                }
            }
        }
    }
}

/**
 * The web view and Hop's controls, as classic views laid over the card in the activity's content
 * frame. [place] keeps it on the card (clipped to the part of the card that's on screen). A vertical
 * drag that starts on the video is handed to the screen underneath, so the list still scrolls.
 */
private class VideoOverlay(private val anchor: View, private val kind: LinkKind.YouTubeVideo, private val state: InlinePlayerState) {
    private val content: FrameLayout? = anchor.rootView.findViewById(android.R.id.content)
    private var web: WebView? = null
    private var holder: Holder? = null

    fun js(code: String) {
        web?.evaluateJavascript("if(window.player&&player.getPlayerState){$code}", null)
    }

    fun attach(parent: androidx.compose.runtime.CompositionContext, controls: @Composable ((String) -> Unit) -> Unit) {
        val frame = content ?: return
        val ctx = anchor.context
        val w = InlinePlayerWebView.create(ctx, kind, state)
        val compose = ComposeView(ctx).apply {
            setParentCompositionContext(parent)
            setContent { controls(::js) }
        }
        val h = Holder(ctx, frame).apply {
            addView(w, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(compose, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            visibility = View.INVISIBLE
        }
        frame.addView(h, FrameLayout.LayoutParams(1, 1))
        web = w
        holder = h
    }

    fun place(c: LayoutCoordinates) {
        val h = holder ?: return
        val frame = content ?: return
        val pos = c.positionInWindow()
        val size = c.size
        val visible = c.boundsInWindow()
        val at = IntArray(2)
        frame.getLocationInWindow(at)
        val lp = h.layoutParams
        if (lp.width != size.width || lp.height != size.height) {
            lp.width = size.width
            lp.height = size.height
            h.layoutParams = lp
        }
        h.translationX = pos.x - at[0]
        h.translationY = pos.y - at[1]
        if (visible.width <= 0f || visible.height <= 0f) {
            h.visibility = View.INVISIBLE
        } else {
            h.clipBounds = android.graphics.Rect(
                (visible.left - pos.x).toInt(), (visible.top - pos.y).toInt(),
                (visible.right - pos.x).toInt(), (visible.bottom - pos.y).toInt(),
            )
            h.visibility = View.VISIBLE
        }
    }

    fun detach() {
        holder?.let { content?.removeView(it) }
        web?.let(InlinePlayerWebView::release)
        holder = null
        web = null
    }

    private class Holder(ctx: Context, private val frame: FrameLayout) : FrameLayout(ctx) {
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var down: MotionEvent? = null
        private var forwarding = false

        private fun screen(): View? = (0 until frame.childCount).map(frame::getChildAt).firstOrNull { it !is Holder }

        private fun forward(e: MotionEvent) {
            val target = screen() ?: return
            val ev = MotionEvent.obtain(e)
            ev.offsetLocation(left + translationX - target.left - target.translationX, top + translationY - target.top - target.translationY)
            target.dispatchTouchEvent(ev)
            ev.recycle()
        }

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    forwarding = false
                    down?.recycle()
                    down = MotionEvent.obtain(e)
                }
                MotionEvent.ACTION_MOVE -> {
                    val d = down
                    if (!forwarding && d != null) {
                        val dx = abs(e.x - d.x)
                        val dy = abs(e.y - d.y)
                        if (dy > slop && dy > dx) {
                            // A scroll, not a tap on the video: the controls let go and the screen takes it.
                            val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                            super.dispatchTouchEvent(cancel)
                            cancel.recycle()
                            forwarding = true
                            forward(d)
                        }
                    }
                }
            }
            if (forwarding) {
                forward(e)
                if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) forwarding = false
                return true
            }
            return super.dispatchTouchEvent(e)
        }
    }
}

@Composable
private fun PlayerButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.size(36.dp).clickable(onClick = onClick).semantics { contentDescription = label }.testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(20.dp), tint = HopTheme.colors.onStage) }
}

/** A thin bar: tap or drag to seek. Dragging shows where you'll land and seeks on release. */
@Composable
private fun SeekBar(state: InlinePlayerState, onSeek: (Float) -> Unit) {
    var drag by remember { mutableStateOf<Float?>(null) }
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(24.dp)
            .testTag("youtube-seek"),
    ) {
        val w = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val dur = state.duration
        fun at(x: Float) = (x / w).coerceIn(0f, 1f) * dur
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(dur) {
                    detectTapGestures { o -> if (dur > 0f) onSeek(at(o.x)) }
                }
                .pointerInput(dur) {
                    detectHorizontalDragGestures(
                        onDragStart = { o -> if (dur > 0f) drag = at(o.x) },
                        onDragEnd = { drag?.let(onSeek); drag = null },
                        onDragCancel = { drag = null },
                        onHorizontalDrag = { change, _ -> change.consume(); if (dur > 0f) drag = at(change.position.x) },
                    )
                },
        ) {
            val shown = drag ?: state.position
            val played = if (dur > 0f) (shown / dur).coerceIn(0f, 1f) else 0f
            Box(Modifier.align(Alignment.CenterStart).fillMaxWidth().height(3.dp).background(HopTheme.colors.onStage.copy(alpha = 0.3f)))
            Box(Modifier.align(Alignment.CenterStart).fillMaxWidth(state.loaded).height(3.dp).background(HopTheme.colors.onStage.copy(alpha = 0.5f)))
            Box(Modifier.align(Alignment.CenterStart).fillMaxWidth(played).height(3.dp).background(HopTheme.colors.accent))
            Row(Modifier.align(Alignment.CenterStart)) {
                Spacer(Modifier.width(with(androidx.compose.ui.platform.LocalDensity.current) { (played * w).toDp() } - 6.dp))
                Box(Modifier.size(12.dp).background(HopTheme.colors.accent, CircleShape))
            }
        }
    }
}

/**
 * The web view behind [InlineYouTube]: YouTube's IFrame player API on the privacy-enhanced host, with
 * its controls off, reporting its state to [state]. Same restrictions as [YouTubeWebView]: no file or
 * content access, no third-party cookies, no permissions, no navigation.
 */
internal object InlinePlayerWebView {
    private val main = Handler(Looper.getMainLooper())

    /** Called from the page (on a web view thread): numbers only, nothing that can act. */
    private class Bridge(private val state: InlinePlayerState) {
        @JavascriptInterface
        fun state(s: Int, pos: Double, dur: Double, frac: Double, muted: Boolean) {
            main.post { state.update(s, pos.toFloat(), dur.toFloat(), frac.toFloat(), muted) }
        }

        @JavascriptInterface
        fun error(code: Int) {
            main.post { state.error = code }
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    fun create(context: Context, kind: LinkKind.YouTubeVideo, state: InlinePlayerState): WebView =
        WebView(context).apply {
            setBackgroundColor(AndroidColor.BLACK)
            setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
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
            addJavascriptInterface(Bridge(state), "HopPlayer")
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) = request.deny()
                override fun getDefaultVideoPoster() = null
                override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                    if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) Log.w("hop-video", "${m.message()} (${m.sourceId()}:${m.lineNumber()})")
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                // The player never leaves the page.
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.isForMainFrame
            }
            loadDataWithBaseURL("https://social.hop/", page(kind.id, kind.startSeconds), "text/html", "utf-8", null)
        }

    internal fun page(id: String, start: Int): String {
        // The id is already checked (YouTube.cleanId: letters, digits, - and _), so it is safe in the page.
        require(id.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        return """<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#p,iframe{border:0;width:100%;height:100%}</style></head>
<body><div id="p"></div>
<script>
var player;
function report(){try{HopPlayer.state(player.getPlayerState(),player.getCurrentTime()||0,player.getDuration()||0,player.getVideoLoadedFraction()||0,player.isMuted())}catch(e){}}
function onYouTubeIframeAPIReady(){
 player=new YT.Player('p',{host:'https://www.youtube-nocookie.com',videoId:'$id',
  playerVars:{autoplay:1,controls:0,playsinline:1,start:${start.coerceAtLeast(0)},rel:0,iv_load_policy:3,fs:0,disablekb:1,modestbranding:1},
  events:{onReady:function(e){e.target.playVideo();report();setInterval(report,250)},
          onStateChange:report,
          onError:function(e){HopPlayer.error(e.data)}}});
}
</script>
<script src="https://www.youtube.com/iframe_api"></script>
</body></html>"""
    }

    fun release(web: WebView) {
        web.removeJavascriptInterface("HopPlayer")
        web.stopLoading()
        web.loadUrl("about:blank")
        web.onPause()
        web.removeAllViews()
        web.destroy()
    }
}
