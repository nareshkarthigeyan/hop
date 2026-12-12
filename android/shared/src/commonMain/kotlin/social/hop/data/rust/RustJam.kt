package social.hop.data.rust

import social.hop.data.model.FriendJam
import social.hop.data.model.HopEvent
import social.hop.data.model.Jam
import social.hop.data.model.JamChatLine
import social.hop.data.model.JamCommand
import social.hop.data.model.JamControlMode
import social.hop.data.model.JamInvite
import social.hop.data.model.JamLinkPreview
import social.hop.data.model.JamTrack
import uniffi.hop.HopNode
import uniffi.hop.FriendJamView as CoreFriendJam
import uniffi.hop.HopEvent as CoreEvent
import uniffi.hop.JamChatLine as CoreLine
import uniffi.hop.JamCommand as CoreCommand
import uniffi.hop.JamControlMode as CoreControl
import uniffi.hop.JamInviteView as CoreInvite
import uniffi.hop.JamTrackInput as CoreTrackInput
import uniffi.hop.JamView as CoreJam

/** jam: the Jam API over the uniffi `HopNode` (docs/ARCHITECTURE.md "Jam"). */
internal object RustJam {
    const val AVAILABLE = true

    fun start(n: HopNode, chat: String, title: String): Jam = n.jamStart(chat, title).toApp()
    fun join(n: HopNode, chat: String, messageId: String): Jam = n.jamJoin(chat, messageId).toApp()
    fun invite(n: HopNode, chat: String) = n.jamInvite(chat)
    fun command(n: HopNode, c: JamCommand) = n.jamCommand(c.toCore())
    fun chat(n: HopNode, text: String) = n.jamChat(text)
    fun leave(n: HopNode, end: Boolean) = n.jamLeave(end)
    fun setControl(n: HopNode, mode: JamControlMode) = n.jamSetControl(mode.toCore())
    fun grantControl(n: HopNode, member: String, granted: Boolean) = n.jamGrantControl(member, granted)
    fun makeHost(n: HopNode, member: String) = n.jamMakeHost(member)
    fun current(n: HopNode): Jam? = n.jamCurrent()?.toApp()
    fun chatLog(n: HopNode): List<JamChatLine> = n.jamChatLog().map { it.toApp() }

    // #92: personal Jams.
    fun startPersonal(n: HopNode, title: String, friendsCanJoin: Boolean, showToFriends: Boolean): Jam =
        n.jamStartPersonal(title, friendsCanJoin, showToFriends).toApp()
    fun friendsJams(n: HopNode): List<FriendJam> = n.friendsJams().map { it.toApp() }
    fun joinFriend(n: HopNode, host: String): Jam = n.jamJoinFriend(host).toApp()

    // #130: links to a Jam.
    fun shareLink(n: HopNode, fresh: Boolean): String = n.jamShareLink(fresh)
    fun linkPreview(n: HopNode, code: String): JamLinkPreview = n.jamLinkPreview(code).let {
        JamLinkPreview(room = it.room, title = it.title, from = it.from.toApp(), friends = it.friends, joined = it.joined)
    }
    fun joinLink(n: HopNode, code: String): Jam = n.jamJoinLink(code).toApp()

    fun event(e: CoreEvent): HopEvent? = when (e) {
        is CoreEvent.JamChanged -> HopEvent.JamChanged(e.jam.toApp())
        is CoreEvent.JamChat -> HopEvent.JamChat(e.line.toApp())
        is CoreEvent.JamAction -> e.action.let { a ->
            HopEvent.JamAction(social.hop.data.model.JamAction(a.by.toApp(), a.fromMe, a.kind, a.title, a.count.toInt(), a.positionMs.toLong()))
        }
        is CoreEvent.JamEnded -> HopEvent.JamEnded(e.room, e.chat, e.reason)
        is CoreEvent.JamInvited -> HopEvent.JamInvited(e.chat, e.messageId, e.from.toApp(), e.title)
        is CoreEvent.FriendsJamsChanged -> HopEvent.FriendsJamsChanged
        else -> null
    }

    fun invite(v: CoreInvite?, chat: String): JamInvite? = v?.let { JamInvite(chat, it.room, it.title, it.host.toApp(), it.ended, it.joined, isPrivate = it.isPrivate) }

    private fun uniffi.hop.JamTrackView.toApp() = JamTrack(id.toInt(), videoId, title, artist, durationMs.toLong(), addedBy.toApp())

    private fun CoreFriendJam.toApp() = FriendJam(
        room = room,
        host = host.toApp(),
        title = title,
        track = track?.toApp(),
        playing = playing,
        listeners = listeners.map { it.toApp() },
        canJoin = canJoin,
        joined = joined,
        startedMs = startedMs,
        activeMs = activeMs,
    )

    private fun CoreJam.toApp() = Jam(
        room = room,
        chat = chat,
        title = title,
        host = host.toApp(),
        amHost = amHost,
        members = members.map { it.toApp() },
        queue = queue.map { it.toApp() },
        current = current?.toInt(),
        playing = playing,
        positionMs = positionMs.toLong(),
        atMs = atMs,
        rev = rev.toLong(),
        connected = connected,
        control = when (control) {
            CoreControl.EVERYONE -> JamControlMode.Everyone
            CoreControl.HOST_ONLY -> JamControlMode.HostOnly
            CoreControl.CHOSEN -> JamControlMode.Chosen
        },
        controllers = controllers,
        canControl = canControl,
        personal = personal,
        shuffle = shuffle,
        unshuffled = unshuffled.map { it.toInt() },
        keepGoing = keepGoing,
        isPrivate = isPrivate,
        canShare = canShare,
    )

    private fun JamControlMode.toCore(): CoreControl = when (this) {
        JamControlMode.Everyone -> CoreControl.EVERYONE
        JamControlMode.HostOnly -> CoreControl.HOST_ONLY
        JamControlMode.Chosen -> CoreControl.CHOSEN
    }

    private fun CoreLine.toApp() = JamChatLine(id.toLong(), author.toApp(), fromMe, text, ts)

    private fun JamCommand.toCore(): CoreCommand = when (this) {
        is JamCommand.Add -> CoreCommand.Add(
            tracks.map { CoreTrackInput(it.videoId, it.title, it.artist, it.durationMs.coerceIn(0, UInt.MAX_VALUE.toLong()).toUInt()) },
            playNext,
        )
        is JamCommand.Remove -> CoreCommand.Remove(item.toUInt())
        is JamCommand.Move -> CoreCommand.Move(item.toUInt(), to.coerceAtLeast(0).toUInt())
        is JamCommand.Select -> CoreCommand.Select(item.toUInt())
        JamCommand.Play -> CoreCommand.Play
        JamCommand.Pause -> CoreCommand.Pause
        is JamCommand.Seek -> CoreCommand.Seek(positionMs.coerceAtLeast(0).toULong())
        JamCommand.Next -> CoreCommand.Next
        JamCommand.Prev -> CoreCommand.Prev
        is JamCommand.Ended -> CoreCommand.Ended(item.toUInt())
        JamCommand.Clear -> CoreCommand.Clear
        is JamCommand.Shuffle -> CoreCommand.Shuffle(order.map { it.toUInt() })
        is JamCommand.SetShuffle -> CoreCommand.SetShuffle(on, order.map { it.toUInt() })
        is JamCommand.SetKeepGoing -> CoreCommand.SetKeepGoing(on)
        is JamCommand.SetPrivate -> CoreCommand.SetPrivate(on)
    }
}
