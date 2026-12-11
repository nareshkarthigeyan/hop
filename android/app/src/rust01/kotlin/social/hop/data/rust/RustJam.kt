package social.hop.data.rust

import social.hop.data.model.HopEvent
import social.hop.data.model.HopException
import social.hop.data.model.Jam
import social.hop.data.model.JamChatLine
import social.hop.data.model.JamCommand
import uniffi.hop.HopNode

/** jam: compiled with bindings older than Jam: it reports that the core is too old. */
internal object RustJam {
    const val AVAILABLE = false

    private fun old(): Nothing = throw HopException.Unavailable("Jam needs a newer Hop core.")

    fun start(n: HopNode, chat: String, title: String): Jam = old()
    fun join(n: HopNode, chat: String, messageId: String): Jam = old()
    fun invite(n: HopNode, chat: String): Unit = old()
    fun command(n: HopNode, c: JamCommand): Unit = old()
    fun chat(n: HopNode, text: String): Unit = old()
    fun leave(n: HopNode, end: Boolean) {}
    fun setControl(n: HopNode, mode: social.hop.data.model.JamControlMode): Unit = old()
    fun grantControl(n: HopNode, member: String, granted: Boolean): Unit = old()
    fun makeHost(n: HopNode, member: String): Unit = old()
    fun current(n: HopNode): Jam? = null
    fun chatLog(n: HopNode): List<JamChatLine> = emptyList()
    fun startPersonal(n: HopNode, title: String, friendsCanJoin: Boolean, showToFriends: Boolean): Jam = old()
    fun friendsJams(n: HopNode): List<social.hop.data.model.FriendJam> = emptyList()
    fun joinFriend(n: HopNode, host: String): Jam = old()
    fun shareLink(n: HopNode, fresh: Boolean): String = old()
    fun linkPreview(n: HopNode, code: String): social.hop.data.model.JamLinkPreview = old()
    fun joinLink(n: HopNode, code: String): Jam = old()
    fun event(e: Any): HopEvent? = null
}
