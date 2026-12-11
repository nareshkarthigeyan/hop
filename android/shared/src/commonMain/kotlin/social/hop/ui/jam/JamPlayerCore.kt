package social.hop.ui.jam

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.LayoutCoordinates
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
    /**
     * The video that has shown a picture (played past its start); until the current one has,
     * the player stays see-through and its slot shows the thumbnail (a joiner's video is black
     * for a few seconds while YouTube loads).
     */
    var framed by mutableStateOf("")
    /** The picture is up for [id]. */
    fun showsPicture(id: String?): Boolean = id != null && id.isNotEmpty() && framed == id && videoId == id
    /** (YouTube error code, video id), e.g. 101/150 when the owner doesn't allow embedding. */
    var error by mutableStateOf<Pair<Int, String>?>(null)
    /**
     * Called on the main thread after each report from the page, with the player state before
     * it ([JamPlayerCore.observe] and the media session follow it).
     */
    var onReport: ((before: Int) -> Unit)? = null
    /** After each report: the picture may have come or gone (the player fades it in). */
    internal var onPicture: (() -> Unit)? = null
}

/**
 * Where the player's picture may go, highest priority last: the mini-player's thumbnail, the
 * Jam screen's video area, Zen's big player, full screen, and the picture-in-picture window.
 */
enum class JamSlot { Mini, Screen, Zen, Full, Pip }

/**
 * The Jam's one YouTube player, whatever shows it: the shared timeline ([sync]), holding back
 * on this device only ([suspend], [heldByPlayer]) and the page's reports. A platform's
 * [JamPlayer] runs [PAGE] in its web engine (Android's WebView, the desktop's Chromium) and
 * lays the picture over whichever [JamSlot] is showing.
 */
abstract class JamPlayerCore {
    val state = JamPlayerState()
    private var loaded: String? = null
    private var endedFor: Int? = null
    private var failedFor: Int? = null

    /** Runs [code] in the page (the player may not be there yet). */
    protected abstract fun evaluate(code: String)

    /** A clock that never jumps (ms). */
    protected open fun monotonicMs(): Long = System.nanoTime() / 1_000_000

    protected fun js(code: String) = evaluate("if(window.player&&player.getPlayerState){$code}")

    /** Forgets the loaded video (the page was reloaded or the player made again). */
    protected fun forgetLoaded() {
        loaded = null
    }

    // ---- reports from the page, on the main thread ----

    fun reportReady() {
        state.ready = true
    }

    fun reportState(s: Int, pos: Double, dur: Double, id: String) {
        val clean = id.takeIf { social.hop.jam.JamLinks.isVideoId(it) }.orEmpty()
        val before = state.state
        state.state = s
        state.position = pos.toFloat()
        if (dur > 0) state.duration = dur.toFloat()
        if (clean.isNotEmpty() && clean != state.videoId) {
            state.videoId = clean
            state.error = null
        }
        // Playing and past its start: there is a picture.
        if (s == 1 && pos > 0.05 && clean.isNotEmpty()) state.framed = clean
        state.onPicture?.invoke()
        state.onReport?.invoke(before)
    }

    fun reportError(code: Int, id: String) {
        state.error = code to id
    }

    // ---- holding back, on this device only ----

    /** Not on screen: paused here (not for the room) until [resume]. */
    var suspended = false
        private set

    fun suspend() {
        if (suspended) return
        suspended = true
        pauseOwn()
    }

    fun resume() {
        suspended = false
    }

    /**
     * The player paused itself while the room plays (the sound was taken by a call or another
     * app). Paused here only, and left paused until it plays again by itself or [playHere].
     */
    var heldByPlayer = false
        private set

    /** When this code last paused the player, to tell its own pauses from the player's. */
    private var ownPauseAt = Long.MIN_VALUE / 2

    /** The player is moving (between windows): the pause that follows is ours. */
    protected fun moving() {
        ownPauseAt = monotonicMs()
    }

    protected fun pauseOwn() {
        ownPauseAt = monotonicMs()
        js("player.pauseVideo()")
    }

    /** After a report from the page that the state went from [before] to [JamPlayerState.state]. */
    fun observe(before: Int, roomPlaying: Boolean) {
        heldByPlayer = social.hop.jam.JamSession.heldByPlayer(
            held = heldByPlayer,
            before = before,
            after = state.state,
            roomPlaying = roomPlaying,
            sinceOwnPauseMs = monotonicMs() - ownPauseAt,
        )
    }

    /** Play again here after the player held itself back. */
    fun playHere() {
        heldByPlayer = false
    }

    /** This device's volume for the Jam, 0..100 (the player's own; nobody else hears a change). */
    fun setVolume(percent: Int) = js("player.setVolume(${percent.coerceIn(0, 100)})")

    /**
     * Brings the player onto the shared timeline: the right video, playing or paused like the
     * room, and within [social.hop.data.model.JamLimits.DRIFT_MS] of where it should be.
     * [send] reports the end of a track (and, for the host, a video that can't play here).
     */
    fun sync(j: Jam?, now: Long, send: (JamCommand) -> Unit, onUnplayable: (String) -> Unit) {
        if (!state.ready) return
        if (suspended || heldByPlayer) {
            if (state.state == 1 || state.state == 3) pauseOwn()
            return
        }
        val t = j?.currentTrack
        if (t == null) {
            if (state.state == 1 || state.state == 3) pauseOwn()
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
        // The same track playing again (Play after the end, or picked again): its end counts again.
        if (endedFor == t.id && j.playing && (t.durationMs <= 0 || expected < t.durationMs - 2_000)) endedFor = null
        // A player that stalls at the very end never says so: the host ends the track once the
        // room's timeline is well past its length.
        if (j.amHost && j.playing && t.durationMs > 0 && endedFor != t.id &&
            j.positionMs + (now - j.atMs) > t.durationMs + END_GRACE_MS
        ) {
            endedFor = t.id
            send(JamCommand.Ended(t.id))
            return
        }
        when {
            state.state == 0 -> {
                if (endedFor != t.id) {
                    endedFor = t.id
                    send(JamCommand.Ended(t.id))
                }
                return
            }
            j.playing && (state.state == 2 || state.state == 5 || state.state == -1) -> js("player.playVideo()")
            !j.playing && (state.state == 1 || state.state == 3) -> pauseOwn()
        }
        if (state.state == 3) return
        JamClock.correction((state.position * 1000).toLong(), expected)?.let { at ->
            js("player.seekTo(${at / 1000.0},true)")
        }
    }

    companion object {
        const val END_GRACE_MS = 5_000L

        /**
         * The player page: YouTube's IFrame player, reporting through `HopJam` (a JavaScript
         * interface on Android, a small shim over Chromium's message router on the desktop).
         * Video ids reach the page only after JamLinks.isVideoId (letters, digits, - and _).
         */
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

/** The platform's player: [JamPlayerCore] in a web engine, laid over the slot that shows it. */
expect class JamPlayer : JamPlayerCore {
    /** [overlay] controls are drawn over the picture by the player (Android); else the slot draws them under it. */
    val carriesOverlays: Boolean

    /** [slot] shows the picture at [c] (call again whenever it moves). */
    fun claim(slot: JamSlot, c: LayoutCoordinates)

    /** [slot] no longer shows the picture. */
    fun release(slot: JamSlot)

    /** [content] over the picture while [slot] shows it, composed as part of [parent]; null takes it away. */
    fun overlay(slot: JamSlot, parent: CompositionContext, content: (@Composable () -> Unit)?)
}
