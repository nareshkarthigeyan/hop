package social.hop.jam

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.Edition
import social.hop.data.model.Jam
import social.hop.ui.jam.JamPlayer

/**
 * The Jam's player for the whole app, outside any screen: created when I join a Jam and
 * destroyed when I leave it, whatever happens to the activity in between. It keeps the player
 * on the shared timeline (twice a second and on every change) and decides when this phone's
 * player is held back:
 *
 * - **Background play off** (the Play edition, [Edition.jamBackgroundPlay], or the setting
 *   "Keep playing in the background"): paused here while MainActivity can't be seen; picture-in-
 *   picture keeps it started, so it plays on there. This is how the Jam always worked.
 * - **Background play on**: it plays on with the app hidden, the screen locked or the activity
 *   gone, with [JamPlaybackService] in the foreground for as long as I'm in the Jam. It takes
 *   audio focus: a call or another app's short sound pauses it here and it resumes after; an
 *   app that takes focus for good pauses it until I press play (or come back to Hop).
 *
 * Holding back is always on this phone only: the room plays on for everyone else.
 */
// Holds the application context and the app-wide container only, which live as long as the process.
@android.annotation.SuppressLint("StaticFieldLeak")
object JamPlayback {
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var app: Context? = null
    private var container: AppContainer? = null

    private val _player = MutableStateFlow<JamPlayer?>(null)
    val player: StateFlow<JamPlayer?> = _player.asStateFlow()

    /** MainActivity is started (on screen, or a picture-in-picture window). */
    private val visible = MutableStateFlow(false)

    private val _background = MutableStateFlow(false)
    /** Background play is on: the edition allows it and the setting is on. */
    val background: StateFlow<Boolean> = _background.asStateFlow()

    /** Another app has the audio focus: held back here until it gives it back, or until [playHere]. */
    private var focusLost = false
    private var focusTransient = false
    private var focus: AudioFocusRequest? = null

    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** The player reported something, or was held back or let go: the media session refreshes. */
    val changes: SharedFlow<Unit> = _changes

    /** Held back on this phone right now (paused here, not for the room). */
    val heldHere: Boolean get() = _player.value?.suspended == true

    fun start(context: Context, container: AppContainer) {
        if (app != null) return
        app = context.applicationContext
        this.container = container
        val jam = container.jam
        main.launch {
            container.prefs.settings.map { Edition.jamBackgroundPlay && it.jamBackground }.distinctUntilChanged().collect {
                _background.value = it
                if (!it) abandonFocus()
                apply()
            }
        }
        main.launch {
            jam.jam.map { it?.room }.distinctUntilChanged().collect { room ->
                if (room == null) end() else if (_player.value == null) create()
            }
        }
        main.launch {
            jam.jam.collect {
                sync()
                if (it?.playing == true && _background.value) takeFocus()
            }
        }
        main.launch {
            while (true) {
                delay(500)
                sync()
            }
        }
        // The service runs while I'm in a Jam with background play on. It can only be started
        // while the app is in front (Android 12+), so it starts with the Jam and stays until it ends.
        main.launch {
            combine(jam.jam.map { it != null }.distinctUntilChanged(), _background, visible) { inJam, bg, vis -> Triple(inJam, bg, vis) }
                .collect { (inJam, bg, vis) ->
                    when {
                        !inJam || !bg -> JamPlaybackService.stop(context)
                        vis || !JamPlaybackService.running -> JamPlaybackService.start(context)
                    }
                }
        }
    }

    /** From MainActivity: it was started or stopped. */
    fun setVisible(v: Boolean) {
        if (visible.value == v) return
        visible.value = v
        // Back in Hop after another app took the sound for good: the Jam plays again here.
        if (v && focusLost && !focusTransient && _background.value) {
            focusLost = false
            if (container?.jam?.jam?.value?.playing == true) takeFocus()
        }
        apply()
    }

    /** The play button of the notification, the lock screen or a headset while the room is already playing. */
    fun playHere() {
        focusLost = false
        if (_background.value) takeFocus()
        apply()
    }

    private fun create() {
        val ctx = app ?: return
        val p = JamPlayer(ctx)
        p.state.onReport = { _changes.tryEmit(Unit) }
        _player.value = p
        apply()
    }

    private fun end() {
        _player.value?.destroy()
        _player.value = null
        focusLost = false
        abandonFocus()
        app?.let { JamPlaybackService.stop(it) }
        _changes.tryEmit(Unit)
    }

    /** Holds the player back, or lets it go, from what's known now. */
    private fun apply() {
        val p = _player.value ?: return
        val bg = _background.value
        p.keepAlive = bg
        val hold = JamSession.hold(bg, visible.value, focusLost)
        if (hold && !p.suspended) {
            p.suspend()
        } else if (!hold && p.suspended) {
            p.resume()
            sync()
        }
        _changes.tryEmit(Unit)
    }

    fun sync() {
        val p = _player.value ?: return
        val c = container ?: return
        p.sync(c.jam.jam.value, System.currentTimeMillis(), c.jam::command) { c.toast(it) }
    }

    /** Where this phone's player is, for the media session: the player's own position when it plays the track. */
    fun positionMs(j: Jam, now: Long): Long {
        val t = j.currentTrack ?: return 0
        val p = _player.value
        if (p != null && p.state.ready && p.state.videoId == t.videoId && (p.suspended || p.state.state == 1 || p.state.state == 2)) {
            return (p.state.position * 1000).toLong()
        }
        return JamClock.expected(j.positionMs, j.atMs, j.playing, now, t.durationMs)
    }

    /** The track's length: the queue's, or what the player found. */
    fun durationMs(j: Jam): Long {
        val t = j.currentTrack ?: return 0
        if (t.durationMs > 0) return t.durationMs
        val p = _player.value ?: return 0
        return if (p.state.videoId == t.videoId) (p.state.duration * 1000).toLong() else 0
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        main.launch {
            when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> {
                    focusLost = false
                    focusTransient = false
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    // Ducking isn't possible for a web view's sound: pause, as for a call.
                    focusLost = true
                    focusTransient = true
                }
                AudioManager.AUDIOFOCUS_LOSS -> {
                    focusLost = true
                    focusTransient = false
                    focus = null
                }
            }
            apply()
        }
    }

    private fun takeFocus() {
        if (focus != null) return
        val am = app?.getSystemService(AudioManager::class.java) ?: return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        when (am.requestAudioFocus(req)) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                focus = req
                focusLost = false
            }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> focus = req
            else -> Unit // a call is on: try again on the next change
        }
    }

    private fun abandonFocus() {
        val f = focus ?: return
        focus = null
        app?.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(f)
    }

    /** Opens Hop on the Jam screen (the notification's tap). */
    fun openIntent(context: Context): Intent = Intent(context, social.hop.MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(EXTRA_OPEN, true)

    /** From MainActivity: opened from the Jam notification. */
    fun handle(intent: Intent?, container: AppContainer) {
        if (intent?.getBooleanExtra(EXTRA_OPEN, false) != true) return
        intent.removeExtra(EXTRA_OPEN)
        if (container.jam.jam.value != null) container.jam.expanded.value = true
    }

    private const val EXTRA_OPEN = "social.hop.jam.open"
}
