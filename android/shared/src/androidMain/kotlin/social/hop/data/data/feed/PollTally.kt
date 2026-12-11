package social.hop.data.feed

import social.hop.data.model.FeedId

/** One vote message: [seq] orders a voter's votes, [ts] is compared with the close. */
data class PollVote(val voter: FeedId, val seq: Long, val ts: Long, val choice: Int)

/**
 * The core's counting rule (hop-store `polls::tally`), for FakeBackend: each
 * voter's latest vote cast at or before the close, with a valid choice.
 */
object PollTally {
    fun current(options: Int, closesAt: Long, votes: List<PollVote>): Map<FeedId, Int> =
        votes.asSequence()
            .filter { it.ts <= closesAt && it.choice in 0 until options }
            .groupBy { it.voter }
            .mapValues { (_, v) -> v.maxBy { it.seq }.choice }

    fun counts(options: Int, closesAt: Long, votes: List<PollVote>): List<Int> {
        val out = IntArray(options)
        for (c in current(options, closesAt, votes).values) out[c]++
        return out.toList()
    }
}
