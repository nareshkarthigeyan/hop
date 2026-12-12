package social.hop.jam

import social.hop.data.model.FeedId
import social.hop.data.model.Jam
import social.hop.data.model.JamAction
import social.hop.data.model.JamControlMode
import social.hop.data.model.Profile

/**
 * Who did what in a Jam, as small lines in its chat ("Maya skipped to “Song”") and, for what
 * others do while you're not reading the chat, a brief toast. Commands come from the core
 * with who sent them; joins, leaves and control changes are read off the room's changes.
 */
object JamActivity {
    /** One thing someone did. [count] adds up while bursts of adds are merged. */
    data class Entry(val by: Profile, val fromMe: Boolean, val text: String, val kind: String, val count: Int = 0, val title: String? = null)

    private fun who(p: Profile, me: Boolean) = if (me) "You" else p.name
    private fun q(t: String?) = t?.let { "“$it”" } ?: "a video"

    fun of(a: JamAction): Entry {
        val n = who(a.by, a.fromMe)
        val text = when (a.kind) {
            "added" -> added(n, a.count, a.title, next = false)
            "added_next" -> added(n, a.count, a.title, next = true)
            "removed" -> "$n removed ${q(a.title)}"
            "moved" -> "$n moved ${q(a.title)}"
            "picked" -> "$n played ${q(a.title)}"
            "played" -> "$n pressed play"
            "paused" -> "$n paused"
            "seeked" -> "$n jumped to ${clock(a.positionMs)}"
            "next" -> if (a.title != null) "$n skipped to ${q(a.title)}" else "$n skipped"
            "prev" -> if (a.title != null) "$n went back to ${q(a.title)}" else "$n went back"
            "cleared" -> "$n cleared the queue"
            "shuffled" -> "$n shuffled up next"
            "shuffle_on" -> "$n turned on shuffle"
            "shuffle_off" -> "$n turned off shuffle"
            "keep_going_on" -> "$n ${JamKeepGoing.activity(true)}"
            "keep_going_off" -> "$n ${JamKeepGoing.activity(false)}"
            "private_on" -> "$n made this Jam private"
            "private_off" -> "$n made this Jam public"
            else -> "$n changed the queue"
        }
        return Entry(a.by, a.fromMe, text, a.kind, a.count, a.title)
    }

    private fun added(n: String, count: Int, title: String?, next: Boolean): String {
        val what = if (count == 1) q(title) else "$count videos"
        return "$n added $what" + if (next) " to play next" else ""
    }

    /** A playlist comes in as several adds: one line, "Alex added 37 videos". Null if [b] doesn't continue [a]. */
    fun merge(a: Entry, b: Entry): Entry? {
        if (a.by.feed != b.by.feed || a.kind != b.kind || a.kind !in setOf("added", "added_next")) return null
        val count = a.count + b.count
        val n = who(b.by, b.fromMe)
        return a.copy(count = count, text = added(n, count, a.title, next = a.kind == "added_next"))
    }

    /** Seeks aren't toasted (a scrub sends several); everything else others do is. */
    fun toasts(e: Entry): Boolean = !e.fromMe && e.kind != "seeked"

    /** Joins, leaves and control changes between two states of the same room. */
    fun diff(was: Jam, now: Jam): List<Entry> {
        if (was.room != now.room) return emptyList()
        val out = ArrayList<Entry>()
        val before = was.members.map { it.feed }.toSet()
        val after = now.members.map { it.feed }.toSet()
        for (p in now.members) if (p.feed !in before) out += Entry(p, p.isMe, "${who(p, p.isMe)} joined", "joined")
        for (p in was.members) if (p.feed !in after) out += Entry(p, p.isMe, "${who(p, p.isMe)} left", "left")
        if (was.host.feed != now.host.feed && now.host.feed in before) {
            out += Entry(now.host, now.host.isMe, "${who(now.host, now.host.isMe)} ${if (now.host.isMe) "are" else "is"} hosting now", "host")
        }
        val h = now.host
        val hn = who(h, h.isMe)
        if (was.control != now.control) {
            out += Entry(
                h, h.isMe,
                when (now.control) {
                    JamControlMode.Everyone -> "$hn let everyone control playback"
                    JamControlMode.HostOnly -> "$hn took control of playback"
                    JamControlMode.Chosen -> "$hn chose who controls playback"
                },
                "control",
            )
        }
        if (now.control == JamControlMode.Chosen && was.control == JamControlMode.Chosen) {
            val names: (FeedId) -> Profile? = { f -> now.members.firstOrNull { it.feed == f } ?: was.members.firstOrNull { it.feed == f } }
            for (f in now.controllers - was.controllers.toSet()) names(f)?.let { p -> out += Entry(h, h.isMe, "$hn gave ${who(p, p.isMe)} control", "control") }
            for (f in was.controllers - now.controllers.toSet()) {
                if (f !in after) continue // left: "left" says it
                names(f)?.let { p -> out += Entry(h, h.isMe, "$hn took back ${if (p.isMe) "your" else p.name + "'s"} control", "control") }
            }
        }
        return out
    }

    private fun clock(ms: Long): String {
        val t = (ms / 1000).coerceAtLeast(0)
        return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t % 3600 / 60, t % 60) else "%d:%02d".format(t / 60, t % 60)
    }
}
