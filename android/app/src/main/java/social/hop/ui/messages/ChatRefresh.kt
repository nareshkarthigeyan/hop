package social.hop.ui.messages

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import social.hop.data.model.HopEvent

/**
 * chat: when an open chat reloads, and how. Pure (and a tiny coroutine helper), so tested.
 *
 * The bug this guards against: a group's inbox line showed a message its open thread did not.
 * The thread reloaded on every matching event by launching a new load each time; loads ran in
 * parallel, so an older one (read before the message was stored) could finish last and put the
 * thread back to the old list, with no later event to correct it. Events that named no chat
 * (the core missed some in a burst, or the block list changed) did not reload it at all, and
 * nothing reloaded it when the screen came back. The inbox, which reloads on any chat event and
 * on resume, showed the message.
 */
object ChatRefresh {
    /**
     * Does [e] concern the open [chat]? An event with an empty chat id means "any chat may have
     * changed" (the core missed events, or the local block list changed). [mediaHashes] are the
     * attachments on screen, whose arrival redraws them.
     */
    fun concerns(chat: String, e: HopEvent, mediaHashes: () -> Set<String> = { emptySet() }): Boolean = when (e) {
        is HopEvent.MessagesChanged -> e.withFeed == chat || e.withFeed.isEmpty()
        is HopEvent.GroupsChanged -> e.groupId == chat || e.groupId.isEmpty()
        is HopEvent.ProfilesChanged -> true
        is HopEvent.ImageReady -> e.hash in mediaHashes()
        is HopEvent.ChatApp -> e.chat == chat // chat lane: a move, a list edit
        else -> false
    }
}

/**
 * Runs [load] one at a time, in [scope]. A [request] while a load runs queues exactly one more
 * run after it (requests coalesce), so the last result applied is always from a load that
 * started after the last request: an older load can never land last and undo a newer one.
 */
class SerialReload(scope: CoroutineScope, private val load: suspend () -> Unit) {
    private val requests = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            for (r in requests) load()
        }
    }

    fun request() {
        requests.trySend(Unit)
    }
}
