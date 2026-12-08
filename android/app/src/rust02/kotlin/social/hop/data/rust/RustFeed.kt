package social.hop.data.rust

import social.hop.data.model.Poll
import social.hop.data.model.Post
import uniffi.hop.HopNode
import uniffi.hop.PostView

/** 0.4 feed features over the bindings: polls. */
internal object RustFeed {
    fun poll(v: PostView): Poll? = v.poll?.let { p ->
        Poll(
            question = p.question,
            options = p.options,
            counts = p.counts.map { it.toInt() },
            totalVotes = p.totalVotes.toInt(),
            closesAt = p.closesAt,
            ended = p.ended,
            myVote = p.myVote?.toInt(),
        )
    }

    fun postPoll(n: HopNode, question: String, options: List<String>, durationSecs: Int): Post =
        n.postPoll(question, options, durationSecs.coerceAtLeast(0).toUInt()).toApp()

    fun votePoll(n: HopNode, postId: String, choice: Int): Post =
        n.votePoll(postId, choice.coerceIn(0, 255).toUByte()).toApp()
}
