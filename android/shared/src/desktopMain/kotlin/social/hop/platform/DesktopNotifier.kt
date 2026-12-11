package social.hop.platform

import social.hop.call.CallUi

/**
 * System notifications on the computer. The app's main() connects [sink] to the tray icon
 * (Compose's TrayState); until then, and in tests, notifications go nowhere. [onOpen] is what
 * clicking one does (bring the window forward).
 */
object DesktopNotifier {
    data class Note(val title: String, val body: String, val kind: Kind = Kind.Info)
    enum class Kind { Info, Message, Call }

    @Volatile var sink: (Note) -> Unit = {}

    /** Off while the window is in front and focused, except for calls (they ring either way). */
    @Volatile var windowFocused: Boolean = false

    fun show(title: String, body: String, kind: Kind = Kind.Info) {
        if (windowFocused && kind != Kind.Call) return
        runCatching { sink(Note(title, body, kind)) }
    }

    fun incomingCall(call: CallUi) {
        val who = call.groupName ?: call.peer.name
        show(if (call.isGroup) "Group call" else "Incoming call", "$who is calling", Kind.Call)
    }
}
