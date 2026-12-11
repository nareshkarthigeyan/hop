package social.hop.ui.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import social.hop.platform.LocalPlatformContext
import social.hop.shared.R
import social.hop.sound.HopSounds
import social.hop.sound.HopSounds.Kind

/** Plays one preview at a time; a new one (or leaving the screen) stops the last. */
/** Matches the level call tones play at during a call (see CallSounds). */
private const val CALL_TONE_GAIN = 0.3f

private class Preview(private val context: Context) {
    private var player: MediaPlayer? = null
    private var ringtone: Ringtone? = null

    fun play(kind: Kind, sound: HopSounds.Sound?, picked: Uri? = null) {
        stop()
        val res = sound?.res
        if (res != null) {
            // Call tones preview at the same reduced level they play at in a call.
            val gain = if (kind == Kind.CallTones) CALL_TONE_GAIN else 1f
            player = HopSounds.player(context, res, AudioAttributes.USAGE_MEDIA, looping = false, volume = gain)
            // Call tones: "connected", then "hang up" right after it.
            if (kind == Kind.CallTones) player?.setOnCompletionListener {
                runCatching { it.release() }
                player = HopSounds.player(context, R.raw.tone_hangup, AudioAttributes.USAGE_MEDIA, looping = false, volume = CALL_TONE_GAIN)
            }
            return
        }
        if (sound?.id == HopSounds.CLASSIC) return
        val uri = picked ?: RingtoneManager.getDefaultUri(if (kind == Kind.Notification) RingtoneManager.TYPE_NOTIFICATION else RingtoneManager.TYPE_RINGTONE)
        ringtone = runCatching { RingtoneManager.getRingtone(context, uri)?.apply { play() } }.getOrNull()
    }

    fun stop() {
        player?.let { runCatching { it.stop() }; runCatching { it.release() } }
        player = null
        runCatching { ringtone?.stop() }
        ringtone = null
    }
}

/** Settings → Notifications → Sounds: ringtone, ringback, notification sound and call tones. */
@Composable
actual fun SoundSettings() {
    val context = LocalPlatformContext.current
    val preview = remember { Preview(context.applicationContext) }
    DisposableEffect(Unit) { onDispose { preview.stop() } }
    var open by remember { mutableStateOf<Kind?>(null) }
    var version by remember { mutableStateOf(0) } // bumps after a choice so labels re-read
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        @Suppress("DEPRECATION")
        val uri: Uri? = if (Build.VERSION.SDK_INT >= 33) r.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
        else r.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        if (uri != null) {
            HopSounds.choose(context, Kind.Ringtone, HopSounds.PICKED + uri)
            version++
        }
    }
    val title = { uri: Uri -> runCatching { RingtoneManager.getRingtone(context, uri)?.getTitle(context) }.getOrNull() }

    SettingsHeader("Sounds")
    for (kind in Kind.entries) {
        val name = when (kind) {
            Kind.Ringtone -> "Ringtone"
            Kind.Ringback -> "While calling"
            Kind.Notification -> "Notification sound"
            Kind.CallTones -> "Call connect and end"
        }
        val current = remember(version, kind) { HopSounds.label(context, kind, title) }
        SettingsValueRow(name, current, tag = "sound-${kind.key}") {
            preview.stop()
            open = if (open == kind) null else kind
        }
        AnimatedVisibility(open == kind) {
            Column {
                val chosen = remember(version, kind) { HopSounds.chosen(context, kind) }
                for (s in HopSounds.choices(kind)) {
                    SettingsChoiceRow(s.label, null, selected = chosen == s.id, tag = "sound-${kind.key}-${s.id}") {
                        HopSounds.choose(context, kind, s.id)
                        version++
                        preview.play(kind, s)
                    }
                }
                if (kind == Kind.Ringtone) {
                    val picked = chosen.startsWith(HopSounds.PICKED)
                    SettingsChoiceRow(
                        if (picked) current else "Pick from phone…",
                        if (picked) "From your phone's ringtones" else null,
                        selected = picked,
                        tag = "sound-ringtone-pick",
                    ) {
                        preview.stop()
                        picker.launch(
                            Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_RINGTONE)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true),
                        )
                    }
                }
            }
        }
    }
    SettingsFootnote("Hop's own sounds are 8-bit by default. Ringing still follows your phone's silent, vibrate and Do Not Disturb settings.")
}
