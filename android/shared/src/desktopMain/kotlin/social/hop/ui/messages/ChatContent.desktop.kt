package social.hop.ui.messages

import androidx.compose.foundation.content.ReceiveContentListener

/** Pasted pictures come with phase 2; text pastes as usual. */
internal actual fun chatContentReceiver(
    context: social.hop.platform.PlatformContext,
    enabled: Boolean,
    onError: (String) -> Unit,
    onPictures: (List<ByteArray>) -> Unit,
): ReceiveContentListener = ReceiveContentListener { it }
