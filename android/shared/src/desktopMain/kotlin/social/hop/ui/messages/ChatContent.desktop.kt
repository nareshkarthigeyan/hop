package social.hop.ui.messages

import androidx.compose.foundation.content.ReceiveContentListener

/**
 * Compose Multiplatform has no Modifier.contentReceiver on the desktop yet (it logs and breaks
 * layout), so the chat field takes plain text; pasting pictures comes with phase 2.
 */
internal actual fun chatContentReceiver(
    context: social.hop.platform.PlatformContext,
    enabled: Boolean,
    onError: (String) -> Unit,
    onPictures: (List<ByteArray>) -> Unit,
): ReceiveContentListener? = null
