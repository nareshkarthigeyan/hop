package social.hop.data.model

/**
 * 0.4: a poll on a post (`PollView`). When a post has one, show [question]
 * instead of the post's text, which is the plain version older apps show.
 */
data class Poll(
    val question: String,
    val options: List<String>,
    /** Votes per option, in option order. */
    val counts: List<Int>,
    val totalVotes: Int,
    /** Unix ms. */
    val closesAt: Long,
    val ended: Boolean,
    /** The option I voted for. */
    val myVote: Int?,
) {
    /** Results show once you voted or the poll ended. */
    val showResults: Boolean get() = ended || myVote != null

    fun share(option: Int): Float = if (totalVotes == 0) 0f else (counts.getOrElse(option) { 0 }.toFloat() / totalVotes)

    /** Indexes of the leading options once there are votes. */
    val leaders: Set<Int>
        get() {
            val max = counts.maxOrNull() ?: 0
            return if (max == 0) emptySet() else counts.indices.filter { counts[it] == max }.toSet()
        }
}

object PollLimits {
    const val MIN_OPTIONS = 2
    const val MAX_OPTIONS = 4
    const val QUESTION_MAX = 200
    const val OPTION_MAX = 50
}
