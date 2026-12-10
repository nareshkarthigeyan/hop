package social.hop.jam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import social.hop.HopApp
import social.hop.R
import social.hop.data.model.Jam

/**
 * Keeps a Jam playing with Hop in the background or the screen locked, like a music app
 * (only where [social.hop.Edition.jamBackgroundPlay]; [JamPlayback] starts and stops it). A
 * `mediaPlayback` foreground service for as long as I'm in the Jam, with a media session: the
 * media notification, the lock-screen controls, Bluetooth and headset buttons. It holds a
 * partial wake lock and a Wi-Fi lock while the Jam plays here.
 *
 * Its buttons send the same commands as the Jam screen ([JamManager.command]), so the host's
 * control rules apply: without control the session offers no controls, and the notification
 * says who has them ([social.hop.data.model.JamControl.hint]).
 */
class JamPlaybackService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var session: MediaSession
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private var shownKey: Any? = null
    private var metaKey: Any? = null
    private var art: Pair<String, Bitmap?>? = null

    private val jams get() = (application as HopApp).container.jam

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        createChannel(this)
        session = MediaSession(this, "HopJam").apply {
            setCallback(callback)
            setSessionActivity(openIntent())
            isActive = true
        }
        foreground(build(jams.jam.value))
        scope.launch {
            merge(jams.jam.map { }, JamPlayback.changes).collect { update() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Started with startForegroundService: in the foreground at once, every time.
        foreground(build(jams.jam.value))
        when (intent?.action) {
            ACTION_PLAY -> press(JamSession.Control.Play)
            ACTION_PAUSE -> press(JamSession.Control.Pause)
            ACTION_NEXT -> press(JamSession.Control.Next)
            ACTION_PREV -> press(JamSession.Control.Prev)
        }
        if (jams.jam.value == null) stopSelf()
        // Nothing to come back to after the process dies: the Jam lives in it.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        locks(false)
        session.isActive = false
        session.release()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun foreground(n: Notification) {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        runCatching { ServiceCompat.startForeground(this, NOTIFICATION_ID, n, type) }
    }

    private fun press(c: JamSession.Control, seekMs: Long = 0) {
        when (val e = JamSession.effect(c, jams.jam.value, JamPlayback.heldHere, seekMs)) {
            is JamSession.Effect.Send -> jams.command(e.cmd)
            JamSession.Effect.PlayHere -> JamPlayback.playHere()
            is JamSession.Effect.PlayHereAndSend -> {
                JamPlayback.playHere()
                jams.command(e.cmd)
            }
            JamSession.Effect.Ignore -> Unit
        }
    }

    private val callback = object : MediaSession.Callback() {
        override fun onPlay() = press(JamSession.Control.Play)
        override fun onPause() = press(JamSession.Control.Pause)
        override fun onSkipToNext() = press(JamSession.Control.Next)
        override fun onSkipToPrevious() = press(JamSession.Control.Prev)
        override fun onSeekTo(pos: Long) = press(JamSession.Control.Seek, pos)
    }

    private fun stateOf(j: Jam): JamSession.State =
        JamSession.state(j, JamPlayback.heldHere, JamPlayback.player.value?.state?.state == 3)

    private fun JamSession.State.platform(): Int = when (this) {
        JamSession.State.Stopped -> PlaybackState.STATE_STOPPED
        JamSession.State.Playing -> PlaybackState.STATE_PLAYING
        JamSession.State.Buffering -> PlaybackState.STATE_BUFFERING
        JamSession.State.Paused -> PlaybackState.STATE_PAUSED
    }

    private fun actionsOf(controls: Set<JamSession.Control>): Long = controls.fold(0L) { a, c ->
        a or when (c) {
            JamSession.Control.Play -> PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE
            JamSession.Control.Pause -> PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE
            JamSession.Control.Next -> PlaybackState.ACTION_SKIP_TO_NEXT
            JamSession.Control.Prev -> PlaybackState.ACTION_SKIP_TO_PREVIOUS
            JamSession.Control.Seek -> PlaybackState.ACTION_SEEK_TO
        }
    }

    private fun update() {
        val j = jams.jam.value ?: return
        val track = j.currentTrack
        val st = stateOf(j)
        val now = System.currentTimeMillis()
        val controls = JamSession.controls(j, JamPlayback.heldHere)
        val actions = actionsOf(controls)
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(st.platform(), JamPlayback.positionMs(j, now), if (st == JamSession.State.Playing) 1f else 0f, SystemClock.elapsedRealtime())
                .build(),
        )
        locks(st == JamSession.State.Playing || st == JamSession.State.Buffering)

        val duration = JamPlayback.durationMs(j)
        val videoId = track?.videoId
        val bitmap = videoId?.let { artFor(it) }
        val mk = listOf(track?.id, track?.title, duration, bitmap != null, j.title)
        if (mk != metaKey) {
            metaKey = mk
            session.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, track?.title ?: j.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, JamSession.artist(j))
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, "Jam · ${j.title}")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, if (duration > 0) duration else -1)
                    .apply { if (bitmap != null) putBitmap(MediaMetadata.METADATA_KEY_ART, bitmap) }
                    .build(),
            )
        }
        val nk = listOf(mk, st, j.canControl, j.control, j.host.name, actions)
        if (nk != shownKey) {
            shownKey = nk
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, build(j))
        }
    }

    private var artLoading: String? = null

    /** The video's YouTube thumbnail: null until fetched (once per video, on its own job), then an update. */
    private fun artFor(videoId: String): Bitmap? {
        art?.let { (id, b) -> if (id == videoId) return b }
        if (artLoading == videoId || !JamLinks.isVideoId(videoId)) return null
        artLoading = videoId
        scope.launch {
            val b = withContext(Dispatchers.IO) {
                runCatching {
                    val c = java.net.URL("https://i.ytimg.com/vi/$videoId/hqdefault.jpg").openConnection() as java.net.HttpURLConnection
                    c.connectTimeout = 8_000
                    c.readTimeout = 8_000
                    try {
                        c.inputStream.use { BitmapFactory.decodeStream(it) }
                    } finally {
                        c.disconnect()
                    }
                }.getOrNull()
            }
            if (artLoading == videoId) artLoading = null
            art = videoId to b
            update()
        }
        return null
    }

    private fun build(j: Jam?): Notification {
        val b = Notification.Builder(this, CHANNEL)
        b.setSmallIcon(R.drawable.ic_stat_hop)
            .setColor(0xFFFF5B2E.toInt())
            .setContentIntent(openIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
        if (j == null) {
            return b.setContentTitle("Jam").setContentText("Leaving the Jam").build()
        }
        val track = j.currentTrack
        b.setContentTitle(track?.title ?: j.title)
        b.setContentText(JamSession.line(j))
        b.setSubText("Jam · ${j.title}")
        art?.let { (id, bmp) -> if (id == track?.videoId && bmp != null) b.setLargeIcon(bmp) }
        val style = Notification.MediaStyle().setMediaSession(session.sessionToken)
        val st = stateOf(j)
        val controls = JamSession.controls(j, JamPlayback.heldHere)
        if (JamSession.Control.Next in controls) {
            b.addAction(action(android.R.drawable.ic_media_previous, "Previous", ACTION_PREV))
            b.addAction(
                if (st == JamSession.State.Playing || st == JamSession.State.Buffering) action(android.R.drawable.ic_media_pause, "Pause", ACTION_PAUSE)
                else action(android.R.drawable.ic_media_play, "Play", ACTION_PLAY),
            )
            b.addAction(action(android.R.drawable.ic_media_next, "Next", ACTION_NEXT))
            style.setShowActionsInCompactView(0, 1, 2)
        } else if (JamSession.Control.Play in controls) {
            b.addAction(action(android.R.drawable.ic_media_play, "Play", ACTION_PLAY))
            style.setShowActionsInCompactView(0)
        }
        b.setStyle(style)
        return b.build()
    }

    private fun action(icon: Int, title: String, what: String): Notification.Action {
        val pi = PendingIntent.getService(
            this, what.hashCode(), Intent(this, JamPlaybackService::class.java).setAction(what),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        @Suppress("DEPRECATION")
        return Notification.Action.Builder(icon, title, pi).build()
    }

    private fun openIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0x7a11, JamPlayback.openIntent(this), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    @Suppress("DEPRECATION")
    private fun locks(on: Boolean) {
        if (on) {
            val w = wake ?: getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hop:jam")?.apply { setReferenceCounted(false) }.also { wake = it }
            // Released when the Jam pauses or ends; the timeout is only a safety net.
            if (w?.isHeld == false) w.acquire(6 * 60 * 60 * 1000L)
            val f = wifi ?: (applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "hop:jam")?.apply { setReferenceCounted(false) }.also { wifi = it }
            if (f?.isHeld == false) f.acquire()
        } else {
            wake?.takeIf { it.isHeld }?.release()
            wifi?.takeIf { it.isHeld }?.release()
        }
    }

    companion object {
        private const val CHANNEL = "jam_playback"
        private const val NOTIFICATION_ID = 0x7a11
        private const val ACTION_PLAY = "social.hop.jam.PLAY"
        private const val ACTION_PAUSE = "social.hop.jam.PAUSE"
        private const val ACTION_NEXT = "social.hop.jam.NEXT"
        private const val ACTION_PREV = "social.hop.jam.PREV"

        @Volatile
        var running = false
            private set

        fun start(context: Context) {
            // Android 12+ refuses a start from the background; the Jam then plays as before.
            runCatching { ContextCompat.startForegroundService(context, Intent(context, JamPlaybackService::class.java)) }
                .onFailure { android.util.Log.w("HopJam", "Couldn't start background play: $it") }
        }

        fun stop(context: Context) {
            if (running) context.stopService(Intent(context, JamPlaybackService::class.java))
        }

        private fun createChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Jam playback", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "What's playing in your Jam, with its controls"
                    setShowBadge(false)
                },
            )
        }
    }
}
