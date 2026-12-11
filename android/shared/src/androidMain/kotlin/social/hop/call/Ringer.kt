package social.hop.call

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings

/** How an incoming call should make itself known, given the phone's sound settings. */
data class RingPlan(val sound: Boolean, val vibrate: Boolean)

/**
 * Silent mode: nothing. Vibrate mode: vibrate only. Normal: the ringtone, plus vibration if the
 * phone vibrates for calls. Do Not Disturb wins over all of it, unless it lets calls from
 * anyone through (Hop callers are never in the phone's contacts or starred list).
 */
fun ringPlan(ringerMode: Int, vibrateWhenRinging: Boolean, dndAllowsCalls: Boolean): RingPlan = when {
    !dndAllowsCalls -> RingPlan(sound = false, vibrate = false)
    ringerMode == AudioManager.RINGER_MODE_SILENT -> RingPlan(sound = false, vibrate = false)
    ringerMode == AudioManager.RINGER_MODE_VIBRATE -> RingPlan(sound = false, vibrate = true)
    else -> RingPlan(sound = true, vibrate = vibrateWhenRinging)
}

/**
 * The chosen ringtone (Hop's 8-bit "Quest" unless changed in Settings → Notifications → Sounds,
 * or the phone's own) and a gentle vibration while a call is coming in.
 */
class Ringer(private val context: Context) {
    private var ringtone: Ringtone? = null
    private var player: android.media.MediaPlayer? = null
    private var vibrator: Vibrator? = null

    @Synchronized
    fun start() {
        stop()
        val am = context.getSystemService(AudioManager::class.java)
        val plan = ringPlan(am?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL, vibrateWhenRinging(), dndAllowsCalls())
        val hop = social.hop.sound.HopSounds.sound(context, social.hop.sound.HopSounds.Kind.Ringtone)
        if (plan.sound && hop?.res != null) {
            player = social.hop.sound.HopSounds.player(context, hop.res, AudioAttributes.USAGE_NOTIFICATION_RINGTONE, looping = true)
        }
        if (plan.sound && player == null) {
            val uri = social.hop.sound.HopSounds.pickedRingtone(context) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ringtone = runCatching {
                RingtoneManager.getRingtone(context, uri)?.apply {
                    audioAttributes = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                    if (Build.VERSION.SDK_INT >= 28) isLooping = true
                    play()
                }
            }.getOrNull()
        }
        if (plan.vibrate) {
            vibrator = (if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java)?.defaultVibrator else @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java))
                ?.takeIf { it.hasVibrator() }
                ?.also {
                    runCatching {
                        it.vibrate(
                            VibrationEffect.createWaveform(longArrayOf(0, 400, 300, 400, 1400), intArrayOf(0, 180, 0, 180, 0), 0),
                            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build(),
                        )
                    }
                }
        }
    }

    @Synchronized
    fun stop() {
        runCatching { ringtone?.stop() }
        ringtone = null
        player?.let { runCatching { it.stop() }; runCatching { it.release() } }
        player = null
        runCatching { vibrator?.cancel() }
        vibrator = null
    }

    /** "Vibrate for calls" (on unless the phone says otherwise). */
    private fun vibrateWhenRinging(): Boolean =
        runCatching { Settings.System.getInt(context.contentResolver, "vibrate_when_ringing", 1) != 0 }.getOrDefault(true)

    private fun dndAllowsCalls(): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return true
        return when (nm.currentInterruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_ALL, NotificationManager.INTERRUPTION_FILTER_UNKNOWN -> true
            NotificationManager.INTERRUPTION_FILTER_PRIORITY -> runCatching {
                val p = nm.notificationPolicy
                p.priorityCategories and NotificationManager.Policy.PRIORITY_CATEGORY_CALLS != 0 &&
                    p.priorityCallSenders == NotificationManager.Policy.PRIORITY_SENDERS_ANY
            }.getOrDefault(false)
            else -> false
        }
    }
}
