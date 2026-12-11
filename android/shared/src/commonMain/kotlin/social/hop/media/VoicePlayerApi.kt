package social.hop.media

import kotlinx.coroutines.flow.StateFlow
import social.hop.platform.PlatformContext

/** Plays one voice note (AAC in M4A) at a time. */
expect class VoicePlayer(context: PlatformContext) {
    /** Hash of the note playing, if any. */
    val playing: StateFlow<String?>

    fun play(hash: String, bytes: ByteArray, onDone: () -> Unit = {})

    /** 0..1 of the note playing. */
    fun progress(): Float

    fun stop()
}
