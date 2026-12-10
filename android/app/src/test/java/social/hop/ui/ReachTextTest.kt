package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.NetworkHealth
import social.hop.data.model.PubHealth
import social.hop.ui.network.ReachText

class ReachTextTest {
    private val now = 1_765_190_000_000L
    private val min = 60_000L

    private fun pub(connected: Boolean, lastSync: Long? = null, seq: Long = 0, name: String? = "Hop pub") =
        PubHealth("@abcdefghijkl", name, auto = false, connected = connected, lastSyncMs = lastSync, mySeq = seq)

    private fun health(
        online: Boolean = true,
        peers: Int = 0,
        pubs: List<PubHealth> = emptyList(),
        seq: Long? = null,
        atPubs: Int = 0,
    ) = NetworkHealth(online, peers, following = 3, friendsOfFriends = 20, pubs = pubs, latestPostSeq = seq, latestPostTs = seq?.let { now - 5 * min }, latestPostPubs = atPubs)

    @Test fun ago() {
        assertEquals("just now", ReachText.ago(now - 10_000, now))
        assertEquals("5 min ago", ReachText.ago(now - 5 * min, now))
        assertEquals("3 h ago", ReachText.ago(now - 3 * 60 * min, now))
        assertEquals("1 day ago", ReachText.ago(now - 24 * 60 * min, now))
        assertEquals("4 days ago", ReachText.ago(now - 4 * 24 * 60 * min, now))
        assertEquals("just now", ReachText.ago(now + 5_000, now)) // clock skew
    }

    @Test fun pubLines() {
        assertEquals("Connected now · synced 2 min ago", ReachText.pubSync(pub(true, now - 2 * min), now))
        assertEquals("Connected now", ReachText.pubSync(pub(true), now))
        assertEquals("Not reachable right now · last synced 3 h ago", ReachText.pubSync(pub(false, now - 180 * min), now))
        assertTrue(ReachText.pubSync(pub(false), now).contains("hasn't synced"))
        assertEquals("Pub abcdefgh", ReachText.pubName(pub(false, name = null)))
        assertEquals("Hop pub", ReachText.pubName(pub(false)))
    }

    @Test fun summaries() {
        assertEquals("You're offline", ReachText.summary(health(online = false)).title)
        val viaPub = ReachText.summary(health(peers = 3, pubs = listOf(pub(true), pub(false))))
        assertEquals("You're reachable", viaPub.title)
        assertTrue(viaPub.body, viaPub.body.startsWith("Your phone is talking to 1 pub and 2 other peers."))
        assertEquals("You're reachable through friends", ReachText.summary(health(peers = 1, pubs = listOf(pub(false)))).title)
        assertTrue(ReachText.summary(health(peers = 1)).body.contains("1 peer is"))
        assertEquals("Online, waiting for peers", ReachText.summary(health()).title)
    }

    @Test fun reach() {
        assertEquals("3 people you've added, 20 friends of friends", ReachText.reach(3, 20).title)
        assertEquals("1 person you've added, 1 friend of a friend", ReachText.reach(1, 1).title)
        assertEquals("Nobody in your network yet", ReachText.reach(0, 0).title)
        assertEquals("No one connected right now", ReachText.peers(0))
        assertEquals("1 connection right now", ReachText.peers(1))
        assertEquals("4 connections right now", ReachText.peers(4))
    }

    @Test fun latestPost() {
        assertEquals("You haven't posted yet", ReachText.latestPost(health(), now).title)
        assertEquals("Your latest post reached a pub (posted 5 min ago)", ReachText.latestPost(health(pubs = listOf(pub(true)), seq = 7, atPubs = 1), now).title)
        assertEquals("Your latest post reached 2 pubs (posted 5 min ago)", ReachText.latestPost(health(pubs = listOf(pub(true), pub(true)), seq = 7, atPubs = 2), now).title)
        assertEquals("Your latest post hasn't reached a pub yet (posted 5 min ago)", ReachText.latestPost(health(pubs = listOf(pub(false)), seq = 7), now).title)
        assertTrue(ReachText.latestPost(health(seq = 7), now).title.startsWith("You're not using a pub"))
    }
}
