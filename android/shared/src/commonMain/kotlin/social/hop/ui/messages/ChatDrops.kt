package social.hop.ui.messages

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** Pictures dropped on the desktop window for the open chat; the chat sends them like pasted ones. */
object ChatDrops {
    private val _pictures = MutableSharedFlow<Pair<String, List<ByteArray>>>(extraBufferCapacity = 4)
    val pictures: SharedFlow<Pair<String, List<ByteArray>>> = _pictures

    fun send(chat: String, pictures: List<ByteArray>) {
        _pictures.tryEmit(chat to pictures)
    }
}
