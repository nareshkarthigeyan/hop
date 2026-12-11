package social.hop.ui.discover

import social.hop.call.OngoingGroupCall
import social.hop.data.model.LiveJam
import social.hop.data.model.LiveJamKind
import social.hop.data.model.Profile

/** profile (#97): a call going on in one of my groups, with its group's name. */
data class LiveCall(val call: OngoingGroupCall, val groupName: String)

/** One card in Live now: one live thing, with the people in it. */
sealed interface LiveItem {
    val key: String
    val people: List<Profile>

    data class Call(val live: LiveCall) : LiveItem {
        override val key get() = "call-" + live.call.groupId
        override val people get() = live.call.participants
    }

    data class Jam(val jam: LiveJam) : LiveItem {
        override val key get() = "jam-" + jam.id
        /**
         * Who's in it, host first. A personal Jam's listeners are who is in the room now, so a host
         * who left (0.9.1: rooms go on without their opener) isn't counted.
         */
        override val people get() = when {
            jam.kind != LiveJamKind.Personal || jam.listeners.isEmpty() -> (listOf(jam.host) + jam.listeners).distinctBy { it.feed }
            else -> jam.listeners.sortedBy { it.feed != jam.host.feed }.distinctBy { it.feed }
        }
    }
}

object LiveNowCopy {
    fun kind(c: OngoingGroupCall): String = if (c.video) "Video call" else "Call"

    /** "♪ Dreams · Fleetwood Mac", or, before the first song, what's going on. */
    fun nowPlaying(j: LiveJam): String = j.nowPlaying?.takeIf { it.isNotBlank() }?.let { "♪ $it" } ?: "Picking the first song"

    fun listening(n: Int): String = if (n == 1) "1 listening" else "$n listening"

    /** A Jam card's name: a group Jam goes by its group; a personal one by whose it is ("Your Jam"). */
    fun jamTitle(j: LiveJam): String = when (j.kind) {
        LiveJamKind.Group -> j.groupName?.takeIf { it.isNotBlank() } ?: j.title
        LiveJamKind.Personal, LiveJamKind.Chat -> if (j.mine) "Your Jam" else "${j.host.name.substringBefore(' ')}'s Jam"
    }

    /** The card's badge: "You're in it", "Your Jam" (a group's, which goes by the group's name), or "Jam". */
    fun badge(j: LiveJam): String = when {
        j.joined -> "You're in it"
        j.mine && j.kind == LiveJamKind.Group -> "Your Jam"
        else -> "Jam"
    }

    /** The card's button: Open (I'm in), Rejoin (mine, which I left) or Join. */
    fun action(j: LiveJam): String = when {
        j.joined -> "Open"
        j.mine -> "Rejoin"
        else -> "Join"
    }

    fun subtitle(cards: Int, online: Int): String = when {
        cards > 0 && online > 0 -> "Calls and Jams you can join, and friends connected to you."
        cards > 0 -> "Calls and Jams you can join."
        else -> AroundYou.onlineLine(online)
    }
}

object LiveNow {
    /**
     * Cards in order: calls first, then Jams: the one I'm in, then mine (0.9.1: listed, so I can
     * go back into one I left while others are in it), then the busiest.
     */
    fun items(calls: List<LiveCall>, jams: List<LiveJam>, me: String?): List<LiveItem> =
        calls.map(LiveItem::Call) +
            jams.distinctBy { it.id }
                .map { j -> if (!j.mine && me != null && j.host.feed == me) j.copy(mine = true) else j }
                .sortedWith(
                    compareByDescending<LiveJam> { it.joined }.thenByDescending { it.mine }
                        .thenByDescending { it.listeners.size }.thenBy { it.id },
                )
                .map(LiveItem::Jam)

    /** Friends online who aren't already on a card: nobody shows twice. */
    fun stillOnline(online: List<Profile>, items: List<LiveItem>): List<Profile> {
        val shown = items.flatMap { it.people }.mapTo(HashSet()) { it.feed }
        return online.distinctBy { it.feed }.filter { it.feed !in shown }
    }
}
