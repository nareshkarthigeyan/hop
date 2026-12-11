package social.hop.ui.messages

import androidx.compose.runtime.Composable

/** Recording voice notes on the desktop is phase 2; they still play here. */
@Composable
internal actual fun VoiceMicButton(
    mic: VoiceMicState,
    enabled: Boolean,
    onSend: (bytes: ByteArray, durationMs: Long, waveform: ByteArray) -> Unit,
) {}
