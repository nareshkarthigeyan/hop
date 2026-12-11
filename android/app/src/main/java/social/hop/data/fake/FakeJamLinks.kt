package social.hop.data.fake

import social.hop.data.model.FeedId
import social.hop.data.model.HopException

/** Tests: what happens to a shared Jam ([FakeBackend.simulateJamLinkChange]). */
enum class FakeJamLinkChange { Ended, NewLink, Unreachable }

/**
 * #130: demo mode's Jam links and private rooms, kept as the core keeps them. A code says which
 * room, who shared it and the Jam's title (the core reads that from the signed code; here it's
 * looked up). Only the newest code of a room lets people in, and only while the room is public.
 */
internal class FakeJamLinks {
    class Link(val room: String, val from: FeedId, val title: String)

    /** Every code made, so an old one still reads (and is refused when used). */
    private val made = HashMap<String, Link>()
    /** Each room's code that works now. */
    private val current = HashMap<String, String>()
    /** Private rooms, and since when: an invite posted after that still lets its people in. */
    private val privateSince = HashMap<String, Long>()
    /** Rooms whose sharer's phone can't be reached (tests). */
    val unreachable = HashSet<String>()
    private var seq = 0

    fun isPrivate(room: String): Boolean = room in privateSince

    /** Makes [room] private ([on]) or public; true if that changed it. */
    fun setPrivate(room: String, on: Boolean, now: Long): Boolean =
        if (on) privateSince.putIfAbsent(room, now) == null else privateSince.remove(room) != null

    /** An invite for [room] posted at [postedMs], for someone not in the room: it can't be joined any more. */
    fun closed(room: String, postedMs: Long): Boolean = privateSince[room]?.let { postedMs <= it } == true

    /** [room]'s link: the same until [fresh] makes a new one (the old one then stops working). */
    fun link(room: String, from: FeedId, title: String, fresh: Boolean): String {
        current[room]?.takeIf { !fresh }?.let { return it }
        val code = "hopj1." + FakeIds.base32(FakeIds.sha256("jam-link:$room:${++seq}")) + FakeIds.base32(FakeIds.sha256("jam-link2:$room:$seq"))
        made[code] = Link(room, from, title)
        current[room] = code
        return code
    }

    fun read(code: String): Link = made[code.trim().lowercase()] ?: throw HopException.Invalid("that isn't a Hop Jam link. Ask for a new one")

    /** Why the sharer's phone turns [code] down now, or null when it lets me in. */
    fun refusal(code: String, ended: Boolean): String? {
        val l = read(code)
        return when {
            l.room in unreachable -> "couldn't reach the person who shared this link. Try again in a moment"
            ended -> "this Jam has ended"
            isPrivate(l.room) -> "this Jam is private now"
            current[l.room] != code.trim().lowercase() -> "this link doesn't work anymore. Ask for a new one"
            else -> null
        }
    }
}
