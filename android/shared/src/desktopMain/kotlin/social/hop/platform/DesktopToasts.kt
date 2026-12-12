package social.hop.platform

import kotlinx.coroutines.flow.MutableSharedFlow

/** Toasts from code without the app container at hand; the desktop window shows them. */
object DesktopToasts {
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    fun show(text: String) {
        messages.tryEmit(text)
    }
}
