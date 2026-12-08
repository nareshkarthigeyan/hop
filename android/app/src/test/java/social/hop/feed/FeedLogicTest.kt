package social.hop.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.feed.BlockList
import social.hop.data.feed.Draft
import social.hop.data.feed.FeedLocalCodec
import social.hop.data.feed.FeedLocalStore
import social.hop.data.feed.Moderation
import social.hop.data.feed.MutedWords
import social.hop.data.feed.PollDraft
import social.hop.data.feed.PollTally
import social.hop.data.feed.PollVote
import social.hop.data.model.Conversation
import social.hop.data.model.Notification
import social.hop.data.model.NotificationGroup
import social.hop.data.model.NotificationKind
import social.hop.data.model.NotificationPriority
import social.hop.data.model.Poll
import social.hop.data.model.Post
import social.hop.data.model.Profile
import social.hop.data.model.QuotedPost

internal fun person(feed: String, isMe: Boolean = false) = Profile(
    feed = feed, handle = feed.trimStart('@'), generatedName = feed, displayName = null, bio = null,
    avatarSeed = ByteArray(32), hop = 1, followingCount = 0, followersCount = 0, postsCount = 0,
    isMe = isMe, iFollow = true, followsMe = true, blocked = false,
)

internal fun post(id: String, author: Profile, text: String?, ts: Long = 1, quote: QuotedPost? = null, repostedBy: Profile? = null, poll: Poll? = null) = Post(
    id = id, author = author, text = text, ts = ts, replyTo = null, replyToHandle = null, quote = quote,
    replyCount = 0, likeCount = 0, repostCount = 0, likedByMe = false, repostedByMe = false, repostedBy = repostedBy, poll = poll,
)

class MutedWordsTest {
    private fun hit(text: String, vararg words: String) = MutedWords.firstMatch(text, words.toList())

    @Test
    fun matchesWholeWordsIgnoringCase() {
        assertEquals("spoiler", hit("Huge SPOILER ahead", "spoiler"))
        assertEquals("spoiler", hit("spoiler!", "spoiler"))
        assertNull(hit("spoilers ahead", "spoiler"))
        assertNull(hit("a category", "cat"))
        assertEquals("cat", hit("my cat, again", "cat"))
    }

    @Test
    fun phrasesHashtagsAndMentions() {
        assertEquals("season finale", hit("The Season  finale".replace("  ", " "), "season finale"))
        assertEquals("finale", hit("#finale tonight", "finale"))
        assertEquals("#finale", hit("watching #finale", "#finale"))
        assertNull(hit("finale tonight", "#finale"))
        assertEquals("@maya", hit("cc @maya", "@maya"))
    }

    @Test
    fun scriptsWithoutSpacesMatchAnywhere() {
        assertEquals("猫", hit("猫が好き", "猫"))
        assertNull(hit("", "x"))
        assertNull(hit("anything", *emptyArray()))
        assertEquals("a b", MutedWords.normalize("  a \n b "))
    }
}

class ModerationTest {
    private val me = person("@me", isMe = true)
    private val ann = person("@ann")
    private val bob = person("@bob")
    private val mod = Moderation(blocked = setOf("@bob"), muted = listOf("spoiler"))

    @Test
    fun hidesBlockedAuthorsRepostsAndQuotes() {
        assertTrue(mod.hides(post("1", bob, "hi")))
        assertTrue(mod.hides(post("2", ann, "hi", repostedBy = bob)))
        assertTrue(mod.hides(post("3", ann, "look", quote = QuotedPost("q", bob, "hi", 1))))
        assertFalse(mod.hides(post("4", ann, "hi")))
    }

    @Test
    fun hidesMutedWordsButNeverMyOwnPosts() {
        assertTrue(mod.hides(post("1", ann, "No spoiler please")))
        assertTrue(mod.hides(post("2", ann, "quoting", quote = QuotedPost("q", ann, "spoiler inside", 1))))
        assertFalse(mod.hides(post("3", me, "my spoiler")))
        val poll = Poll("Best?", listOf("spoiler", "none"), listOf(0, 0), 0, 10, false, null)
        assertTrue(mod.hides(post("4", ann, "fallback", poll = poll)))
    }

    @Test
    fun filtersNotificationsAndConversations() {
        val n = listOf(
            Notification("a", NotificationKind.Like, bob, null, 1, false),
            Notification("b", NotificationKind.Reply, ann, post("r", ann, "spoiler!"), 1, false),
            Notification("c", NotificationKind.Follow, ann, null, 1, false),
        )
        assertEquals(listOf("c"), mod.notifications(n).map { it.id })
        val g = NotificationGroup("g", NotificationKind.Like, NotificationPriority.Low, listOf(ann, bob), 5, null, 1, false)
        val kept = mod.notificationGroups(listOf(g, g.copy(id = "h", actors = listOf(bob), actorCount = 1)))
        assertEquals(listOf("g"), kept.map { it.id })
        assertEquals(listOf(ann), kept[0].actors)
        assertEquals(4, kept[0].actorCount)
        val convos = listOf(Conversation(ann, "hi", 1, 0), Conversation(bob, "hi", 1, 2))
        assertEquals(listOf(ann), mod.conversations(convos).map { it.peer })
        assertTrue(mod.messages("@bob", listOf(social.hop.data.model.ChatMessage("m", false, "x", 1))).isEmpty())
    }
}

class PollTallyTest {
    private fun v(voter: String, seq: Long, ts: Long, choice: Int) = PollVote(voter, seq, ts, choice)

    @Test
    fun latestVoteWins() {
        val votes = listOf(v("a", 1, 10, 0), v("a", 5, 20, 1), v("b", 2, 10, 1), v("c", 3, 10, 0))
        assertEquals(listOf(1, 2), PollTally.counts(2, 100, votes))
        assertEquals(listOf(1, 2), PollTally.counts(2, 100, votes.reversed()))
        assertEquals(1, PollTally.current(2, 100, votes)["a"])
    }

    @Test
    fun endedPollsIgnoreLateVotes() {
        val votes = listOf(v("a", 1, 10, 0), v("a", 2, 60, 1), v("b", 1, 51, 1), v("c", 1, 50, 1))
        assertEquals(listOf(1, 1), PollTally.counts(2, 50, votes))
        assertNull(PollTally.current(2, 50, votes)["b"])
    }

    @Test
    fun invalidChoicesAreIgnored() {
        assertEquals(listOf(1, 0), PollTally.counts(2, 10, listOf(v("a", 1, 1, 0), v("a", 2, 2, 7))))
    }

    @Test
    fun pollModelShares() {
        val p = Poll("q", listOf("a", "b", "c"), listOf(2, 2, 0), 4, 0, true, null)
        assertEquals(0.5f, p.share(0), 0.001f)
        assertEquals(setOf(0, 1), p.leaders)
        assertTrue(p.showResults)
        assertFalse(p.copy(ended = false).showResults)
    }
}

class FeedLocalStoreTest {
    @Test
    fun draftsRoundTripThroughJson() {
        val drafts = listOf(
            Draft("d1", "hello \"world\"\nline", replyTo = "%abc", updatedAt = 5),
            Draft("d2", "Lunch?", poll = PollDraft(listOf("Ramen", "Tacos"), 3600), updatedAt = 6),
        )
        assertEquals(drafts, FeedLocalCodec.decodeDrafts(FeedLocalCodec.encodeDrafts(drafts)))
        assertTrue(FeedLocalCodec.decodeDrafts("not json").isEmpty())
    }

    @Test
    fun bookmarksDraftsMutesAndBlocks() {
        val s = FeedLocalStore()
        assertTrue(s.toggleBookmark("%a"))
        assertTrue(s.toggleBookmark("%b"))
        assertEquals(listOf("%b", "%a"), s.state.value.bookmarks)
        assertFalse(s.toggleBookmark("%a"))
        assertEquals(listOf("%b"), s.state.value.bookmarks)

        s.saveDraft(Draft("d", "x", updatedAt = 1))
        s.saveDraft(Draft("d", "xy", updatedAt = 2))
        assertEquals(listOf("xy"), s.state.value.drafts.map { it.text })
        s.saveDraft(Draft("d", "  ", updatedAt = 3))
        assertTrue("an emptied draft is dropped", s.state.value.drafts.isEmpty())

        assertTrue(s.addMutedWord("  Spoiler "))
        assertFalse(s.addMutedWord("spoiler"))
        assertFalse(s.addMutedWord(" "))
        assertEquals(listOf("Spoiler"), s.state.value.mutedWords)

        s.block("@bob")
        assertTrue(BlockList.refuses("@bob"))
        s.unblock("@bob")
        assertFalse(BlockList.refuses("@bob"))
    }
}
