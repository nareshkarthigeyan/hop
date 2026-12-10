/*
 * Adapted from BitChord, app/src/main/java/com/music/bitchord/ui/player/AndroidPlayerHost.kt
 * (MusicStreamVolume: the music stream's level, followed through a Settings observer because the
 * hardware keys and the system panel change it behind the app's back).
 * Copyright BitChord contributors. Licensed under the GNU GPL v3 (GPL-3.0); Hop is
 * GPL-3.0-or-later. https://github.com/kushagrasinghx/BitChord
 */
package social.hop.ui.jam

import android.content.Context
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlin.math.roundToInt

/**
 * This phone's media volume (`STREAM_MUSIC`, what the Jam's player plays on), for the full
 * player's slider. Only this phone: nobody else in the Jam hears a change.
 */
@Stable
class JamVolume(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)

    /** The device's own steps (often 15 or 25). */
    val max: Int = audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15

    /** False where the volume is fixed (some TVs and cars): no slider then. */
    val adjustable: Boolean = audio != null && !audio.isVolumeFixed

    var level by mutableIntStateOf(read())
        private set

    /** 0..1. */
    val fraction: Float get() = level.toFloat() / max

    fun read(): Int = audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0

    fun refresh() {
        level = read()
    }

    /** Sets the volume to [fraction] (0..1) of the maximum, without the system's own panel. */
    fun set(fraction: Float) {
        val to = (fraction.coerceIn(0f, 1f) * max).roundToInt()
        if (to == level) return
        level = to
        runCatching { audio?.setStreamVolume(AudioManager.STREAM_MUSIC, to, 0) }
        // Do-not-disturb or a fixed stream can refuse: show what it really is.
        level = read()
    }
}

/** The media volume, kept in step with the hardware keys while composed. */
@Composable
fun rememberJamVolume(): JamVolume {
    val context = LocalContext.current
    val v = remember(context) { JamVolume(context.applicationContext) }
    DisposableEffect(v) {
        v.refresh()
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = v.refresh()
        }
        val resolver = context.contentResolver
        resolver.registerContentObserver(Settings.System.CONTENT_URI, true, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return v
}
