package social.hop.ui.network

import social.hop.platform.DeviceWords
import social.hop.data.model.NetworkHealth
import social.hop.data.model.PubHealth

/** A title and a plain-language explanation. */
data class Explained(val title: String, val body: String)

/** The words on the "How reachable am I" screen. Pure, so it is unit-tested. */
object ReachText {

    fun plural(n: Int, one: String, many: String = one + "s"): String = "$n ${if (n == 1) one else many}"

    /** "just now", "5 min ago", "3 h ago", "2 days ago". */
    fun ago(ts: Long, now: Long): String {
        val d = (now - ts).coerceAtLeast(0)
        val min = 60_000L
        return when {
            d < min -> "just now"
            d < 60 * min -> "${d / min} min ago"
            d < 24 * 60 * min -> "${d / (60 * min)} h ago"
            else -> plural((d / (24 * 60 * min)).toInt(), "day") + " ago"
        }
    }

    fun pubName(p: PubHealth): String = p.name?.takeIf { it.isNotBlank() } ?: ("Pub " + p.feed.removePrefix("@").take(8))

    /** Second line of a pub row. */
    fun pubSync(p: PubHealth, now: Long): String = when {
        p.connected && p.lastSyncMs != null -> "Connected now · synced ${ago(p.lastSyncMs, now)}"
        p.connected -> "Connected now"
        p.lastSyncMs != null -> "Not reachable right now · last synced ${ago(p.lastSyncMs, now)}"
        else -> "Not reachable right now · hasn't synced with ${DeviceWords.thisDevice} yet"
    }

    /** The headline at the top of the screen. */
    fun summary(h: NetworkHealth): Explained {
        val pubsUp = h.pubs.count { it.connected }
        return when {
            !h.online && h.peers == 0 -> Explained(
                "You're offline",
                "Nothing can reach ${DeviceWords.thisDevice} right now. Anything you post is kept here and goes out when you're back online.",
            )
            pubsUp > 0 -> Explained(
                "You're reachable",
                "${DeviceWords.yourDeviceCap} is talking to ${plural(pubsUp, "pub")}" +
                    (if (h.peers > pubsUp) " and ${plural(h.peers - pubsUp, "other peer")}" else "") +
                    ". New posts go out right away, and friends can get them even after ${DeviceWords.yourDevice} sleeps.",
            )
            h.peers > 0 -> Explained(
                "You're reachable through friends",
                "No pub is connected, but ${plural(h.peers, "peer")} ${if (h.peers == 1) "is" else "are"} passing posts back and forth with you directly.",
            )
            else -> Explained(
                "Online, waiting for peers",
                "${DeviceWords.yourDeviceCap} is connected to the internet and looking for friends and pubs. That can take a moment.",
            )
        }
    }

    fun peers(n: Int): String = when (n) {
        0 -> "No one connected right now"
        else -> plural(n, "connection") + " right now"
    }

    /** Hop 1 and hop 2: who your phone carries posts for, and how far your own posts can travel. */
    fun reach(following: Int, friendsOfFriends: Int): Explained {
        if (following == 0) {
            return Explained(
                "Nobody in your network yet",
                "Hop spreads posts friend to friend. Add a friend or invite one, and their friends join your network too.",
            )
        }
        return Explained(
            "${plural(following, "person", "people")} you've added, ${plural(friendsOfFriends, "friend of a friend", "friends of friends")}",
            "${DeviceWords.yourDeviceCap} keeps a copy of their posts, and their phones keep copies of each other's. " +
                "A post can hop from phone to phone through friends, so nobody needs a central server to see it.",
        )
    }

    /** Whether my newest post is safe on a pub. */
    fun latestPost(h: NetworkHealth, now: Long): Explained {
        val ts = h.latestPostTs
        val age = if (ts != null) " (posted ${ago(ts, now)})" else ""
        return when {
            h.latestPostSeq == null -> Explained(
                "You haven't posted yet",
                "When you do, your post is copied to your pubs and to friends' phones as soon as they're reachable.",
            )
            h.latestPostPubs > 0 -> Explained(
                "Your latest post reached ${if (h.latestPostPubs == 1) "a pub" else plural(h.latestPostPubs, "pub")}$age",
                "Friends can get it from there even while ${DeviceWords.yourDevice} is off.",
            )
            h.pubs.isEmpty() -> Explained(
                "You're not using a pub$age",
                "Your latest post reaches friends only while ${DeviceWords.yourDevice} and theirs are online at the same time. Add a pub in Settings to fix that.",
            )
            else -> Explained(
                "Your latest post hasn't reached a pub yet$age",
                "It's saved on ${DeviceWords.thisDevice} and goes out as soon as a pub or a friend is reachable.",
            )
        }
    }
}
