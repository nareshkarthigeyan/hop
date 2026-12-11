package social.hop.ui.messages

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import social.hop.data.model.ChatLimits
import social.hop.media.DesktopVoiceRecorder
import social.hop.platform.LocalPlatformContext
import social.hop.platform.cacheDir
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopIcons
import social.hop.ui.theme.HopTheme

/**
 * The mic on the computer: a click starts recording straight into the phone's locked mode (the
 * strip with the timer, waveform and Delete; the mic becomes Send), since there's no thumb to
 * hold. A click on Send sends it. Same format as the phone (AAC in MP4).
 */
@Composable
internal actual fun VoiceMicButton(
    mic: VoiceMicState,
    enabled: Boolean,
    onSend: (bytes: ByteArray, durationMs: Long, waveform: ByteArray) -> Unit,
) {
    val c = HopTheme.colors
    val context = LocalPlatformContext.current
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val recorder = remember { DesktopVoiceRecorder(context.cacheDir) }
    var encoding by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { recorder.cancel(); mic.reset() } }

    fun finish(send: Boolean) {
        if (!send) {
            recorder.cancel()
            mic.reset()
            return
        }
        mic.reset()
        encoding = true
        scope.launch {
            val clip = withContext(Dispatchers.IO) { recorder.finish() }
            encoding = false
            if (clip == null) container.toast("Too short, or this computer couldn't encode it") else onSend(clip.bytes, clip.durationMs, clip.waveform)
        }
    }

    LaunchedEffect(mic.recording) {
        while (mic.recording) {
            mic.levels.add(recorder.sample())
            if (mic.levels.size > VoiceMicState.LEVELS) mic.levels.removeAt(0)
            mic.elapsed = recorder.elapsedMs
            if (mic.elapsed >= ChatLimits.VOICE_MAX_MS) { finish(send = true); break }
            delay(90)
        }
    }
    mic.onDelete = { finish(send = false) }

    if (mic.locked) {
        Box(
            Modifier.size(40.dp).background(c.accent, CircleShape).clickable { finish(send = true) }
                .semantics { contentDescription = "Send voice message" }.testTag("voice-send"),
            contentAlignment = Alignment.Center,
        ) { Icon(HopIcons.Send, null, Modifier.size(20.dp), tint = c.onAccent) }
        return
    }
    Box(
        Modifier.size(40.dp).background(if (enabled && !encoding) c.accent else c.raised, CircleShape)
            .clickable(enabled = enabled && !encoding) {
                if (!recorder.start()) {
                    container.toast(
                        if (DesktopVoiceRecorder.encoder(java.io.File("a"), java.io.File("b")) == null) "Record voice messages on your phone: this computer has no AAC encoder (install ffmpeg)"
                        else "Couldn't use the microphone. Check that Hop may use it in your system settings.",
                    )
                    return@clickable
                }
                mic.reset()
                mic.recording = true
                mic.locked = true
            }
            .semantics { contentDescription = "Record a voice message" }
            .testTag("chat-mic"),
        contentAlignment = Alignment.Center,
    ) { Icon(HopIcons.Mic, null, Modifier.size(20.dp), tint = if (enabled && !encoding) c.onAccent else c.tertiary) }
}
