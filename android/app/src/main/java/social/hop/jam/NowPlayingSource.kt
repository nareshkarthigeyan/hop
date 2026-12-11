package social.hop.jam

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat

/** #116: what other apps are playing, and a way to pause them. */
interface NowPlayingSource {
    /** Hop may read other apps' media sessions (Notification access is on). */
    fun hasAccess(): Boolean

    /** The other app playing now (never Hop itself), or null. */
    fun current(): NowPlaying?

    /** Pauses [packageName]'s player, so the song doesn't play twice. */
    fun pause(packageName: String)

    object None : NowPlayingSource {
        override fun hasAccess() = false
        override fun current(): NowPlaying? = null
        override fun pause(packageName: String) = Unit
    }
}

/**
 * Empty on purpose (#116): Android only lets an app read other apps' media sessions while it has
 * an enabled notification listener. Hop never reads notifications.
 */
class NowPlayingListener : NotificationListenerService()

/** The media sessions Android shares with Hop's [NowPlayingListener]. */
class AndroidNowPlaying(private val context: Context) : NowPlayingSource {
    private val listener = ComponentName(context, NowPlayingListener::class.java)

    /** Debug builds: a session set over adb (see [DebugNowPlaying]), for emulators without media apps. */
    @Volatile var debug: NowPlaying? = null

    override fun hasAccess(): Boolean =
        debug != null || NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

    override fun current(): NowPlaying? {
        debug?.let { return it }
        if (!hasAccess()) return null
        val sessions = runCatching {
            context.getSystemService(MediaSessionManager::class.java)?.getActiveSessions(listener)
        }.getOrNull().orEmpty()
        return sessions.asSequence()
            .filter { it.packageName != context.packageName }
            .mapNotNull { read(it) }
            .firstOrNull { it.playing }
    }

    override fun pause(packageName: String) {
        if (debug?.packageName == packageName) {
            debug = debug?.copy(playing = false)
            return
        }
        runCatching {
            context.getSystemService(MediaSessionManager::class.java)?.getActiveSessions(listener)
                ?.firstOrNull { it.packageName == packageName }?.transportControls?.pause()
        }
    }

    private fun read(c: MediaController): NowPlaying? {
        val m = c.metadata ?: return null
        val s = c.playbackState ?: return null
        val title = m.getString(MediaMetadata.METADATA_KEY_TITLE)?.trim().orEmpty()
        if (title.isEmpty()) return null
        val artist = (m.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: m.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)).orEmpty().trim()
        // The position was read at lastPositionUpdateTime (elapsed realtime): on the wall clock.
        val wallAt = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - s.lastPositionUpdateTime).coerceAtLeast(0)
        return NowPlaying(
            packageName = c.packageName,
            appLabel = label(c.packageName),
            title = title,
            artist = artist,
            durationMs = m.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0),
            positionMs = s.position.coerceAtLeast(0),
            updatedAtMs = wallAt,
            speed = s.playbackSpeed.takeIf { it > 0f } ?: 1f,
            playing = s.state == PlaybackState.STATE_PLAYING,
        )
    }

    private fun label(pkg: String): String = KNOWN_APPS[pkg] ?: runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault("another app")

    companion object {
        /** Names for apps Android may not let Hop look up. */
        val KNOWN_APPS = mapOf(
            "com.spotify.music" to "Spotify",
            "com.google.android.apps.youtube.music" to "YouTube Music",
            "com.google.android.youtube" to "YouTube",
            "app.revanced.android.youtube" to "YouTube",
            "app.rvx.android.youtube" to "YouTube",
            "app.revanced.android.apps.youtube.music" to "YouTube Music",
            "com.apple.android.music" to "Apple Music",
            "com.amazon.mp3" to "Amazon Music",
            "deezer.android.app" to "Deezer",
            "com.soundcloud.android" to "SoundCloud",
            "com.aspiro.tidal" to "Tidal",
            "org.schabi.newpipe" to "NewPipe",
            "in.krosbits.musicolet" to "Musicolet",
            "com.jio.media.jiobeats" to "JioSaavn",
            "com.gaana" to "Gaana",
        )

        /** Opens the system page where Hop's Notification access is turned on. */
        fun openAccessSettings(context: Context) {
            val detail = if (Build.VERSION.SDK_INT >= 30) {
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(context, NowPlayingListener::class.java).flattenToString())
            } else null
            val list = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            for (i in listOfNotNull(detail, list)) {
                if (runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
            }
        }
    }
}

/**
 * Debug builds only: fakes another app's media session, for emulators that have no music app.
 *
 * ```
 * adb shell am broadcast -a social.hop.debug.NOW_PLAYING -p social.hop \
 *   --es title "Bohemian Rhapsody" --es artist Queen --el duration 354000 --el position 60000 [--es app Spotify]
 * adb shell am broadcast -a social.hop.debug.NOW_PLAYING -p social.hop --ez stop true
 * ```
 */
object DebugNowPlaying {
    const val ACTION = "social.hop.debug.NOW_PLAYING"

    fun register(context: Context, source: AndroidNowPlaying, onChange: () -> Unit) {
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                source.debug = if (i.getBooleanExtra("stop", false)) null else NowPlaying(
                    packageName = i.getStringExtra("package") ?: "com.spotify.music",
                    appLabel = i.getStringExtra("app") ?: "Spotify",
                    title = i.getStringExtra("title").orEmpty(),
                    artist = i.getStringExtra("artist").orEmpty(),
                    durationMs = i.getLongExtra("duration", 0),
                    positionMs = i.getLongExtra("position", 0),
                    updatedAtMs = System.currentTimeMillis(),
                )
                onChange()
            }
        }
        val f = IntentFilter(ACTION)
        // Exported so `adb shell am broadcast` reaches it; only debug builds register it.
        androidx.core.content.ContextCompat.registerReceiver(context, r, f, androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
    }
}
