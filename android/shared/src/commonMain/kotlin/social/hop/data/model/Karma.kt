package social.hop.data.model

import java.text.NumberFormat
import java.util.Locale

/*
 * Karma: points for public, signed activity, computed on this phone from the
 * messages it holds (the core's hop_store::karma). Exact for me, a partial view
 * for people far away, like their like counts.
 */

enum class KarmaTier(val threshold: Long, val title: String) {
    Bronze(0, "Bronze"),
    Silver(100, "Silver"),
    Gold(500, "Gold"),
    Platinum(2_000, "Platinum"),
    Diamond(10_000, "Diamond");

    val next: KarmaTier? get() = entries.getOrNull(ordinal + 1)

    /**
     * karma: the longest post this tier may write. Mirrors
     * `hop_store::karma::Tier::post_limit`; Bronze keeps the limit every
     * version of Hop has always taken.
     */
    val postLimit: Int get() = when (this) {
        Bronze -> Limits.POST_MAX_CHARS
        Silver -> 750
        Gold -> 1_000
        Platinum -> 1_500
        Diamond -> Limits.POST_MAX_CHARS_TOP
    }

    companion object {
        fun forTotal(total: Long): KarmaTier = entries.last { total >= it.threshold }

        /** The next tier up with more room to write than [tier]; null at the top. */
        fun moreRoomAfter(tier: KarmaTier): KarmaTier? =
            entries.firstOrNull { it.ordinal > tier.ordinal && it.postLimit > tier.postLimit }
    }
}

/** What earned the points of one breakdown line. [title] reads after a count: "3 text posts". */
enum class KarmaKind(val points: Int, val dailyCap: Int?, val received: Boolean = false) {
    TextPost(3, 5),
    MediaPost(4, 3),
    Reply(2, 10),
    Like(1, 20),
    Share(1, 5),
    ActiveDay(2, null),
    Friend(10, null),
    /** Someone joined through my invite and is my friend (on top of [Friend]). */
    InvitedFriend(15, 3),
    ProfilePhoto(5, null),
    Name(5, null),
    LikeReceived(2, null, received = true),
    ReplyReceived(3, null, received = true),
    ShareReceived(4, null, received = true);

    /** Counts towards an active day (the capped things you do; inviting is capped but isn't one). */
    val activity: Boolean get() = dailyCap != null && this != InvitedFriend

    val title: String get() = when (this) {
        TextPost -> "Text posts"
        MediaPost -> "Media posts"
        Reply -> "Replies"
        Like -> "Likes given"
        Share -> "Reposts and quotes"
        ActiveDay -> "Active days"
        Friend -> "New friends"
        InvitedFriend -> "Friends you invited"
        ProfilePhoto -> "Profile photo"
        Name -> "Name"
        LikeReceived -> "Likes received"
        ReplyReceived -> "Replies received"
        ShareReceived -> "Reposts and quotes of yours"
    }
}

data class KarmaLine(val kind: KarmaKind, val count: Int, val points: Long)

data class Karma(
    val feed: FeedId,
    val total: Long,
    val tier: KarmaTier,
    /** Kinds that earned something, doing first, then received. */
    val breakdown: List<KarmaLine>,
    val receivedTotal: Long,
    /** Earned by actions dated today (UTC). */
    val todayPoints: Long,
    val nextTier: KarmaTier?,
    /** 0 at the top tier. */
    val pointsToNext: Long,
) {
    companion object {
        fun empty(feed: FeedId) = Karma(feed, 0, KarmaTier.Bronze, emptyList(), 0, 0, KarmaTier.Silver, KarmaTier.Silver.threshold)
    }
}

/** For lists: the number and the tier. */
data class KarmaBrief(val feed: FeedId, val total: Long, val tier: KarmaTier = KarmaTier.forTotal(total))

/** My karma moved from [previous] to [total] (a [HopEvent] from the core). */
data class KarmaChanged(
    val total: Long,
    val previous: Long,
    val tier: KarmaTier = KarmaTier.forTotal(total),
    val previousTier: KarmaTier = KarmaTier.forTotal(previous),
) : HopEvent {
    val tierUp: Boolean get() = tier > previousTier
}

/** Numbers and progress for the pill and the sheet. Pure, unit tested. */
object KarmaMath {
    /**
     * Compact numbers for rows and lists: 842, 1.2k, 12k, 999k, 1.2M. Truncates rather than
     * rounds, so a pill never shows more than was earned (1,999 is 1.9k, not 2k).
     */
    fun compact(n: Long): String {
        val v = n.coerceAtLeast(0)
        return when {
            v < 1_000 -> v.toString()
            v < 10_000 -> oneDecimal(v, 1_000, "k")
            v < 1_000_000 -> "${v / 1_000}k"
            v < 10_000_000 -> oneDecimal(v, 1_000_000, "M")
            else -> "${v / 1_000_000}M"
        }
    }

    private fun oneDecimal(v: Long, unit: Long, suffix: String): String {
        val tenths = v * 10 / unit
        return if (tenths % 10 == 0L) "${tenths / 10}$suffix" else "${tenths / 10}.${tenths % 10}$suffix"
    }

    /** The exact number with the locale's thousands separators: 12,345. */
    fun exact(n: Long, locale: Locale = Locale.getDefault()): String =
        NumberFormat.getIntegerInstance(locale).format(n.coerceAtLeast(0))

    /** How far [total] is through its tier, 0..1 (1 at the top tier). */
    fun progress(total: Long): Float {
        val tier = KarmaTier.forTotal(total)
        val next = tier.next ?: return 1f
        val span = (next.threshold - tier.threshold).toFloat()
        return ((total - tier.threshold) / span).coerceIn(0f, 1f)
    }

    /** Points still needed for the next tier; 0 at the top. */
    fun toNext(total: Long): Long {
        val next = KarmaTier.forTotal(total).next ?: return 0
        return (next.threshold - total).coerceAtLeast(0)
    }

    /** "158 to Gold", or "Top tier" at Diamond. */
    fun toNextLabel(total: Long, locale: Locale = Locale.getDefault()): String {
        val next = KarmaTier.forTotal(total).next ?: return "Top tier"
        return "${exact(toNext(total), locale)} to ${next.title}"
    }

    /**
     * karma: what the composer says when someone runs out of room:
     * "Reach Gold to write up to 1,000 characters". Null at the top tier,
     * where there is no more room to earn.
     */
    fun roomHint(tier: KarmaTier, locale: Locale = Locale.getDefault()): String? {
        val next = KarmaTier.moreRoomAfter(tier) ?: return null
        return "Reach ${next.title} to write up to ${exact(next.postLimit.toLong(), locale)} characters"
    }

    /** "+3" for a gain; "" for none; "−2" for a loss. */
    fun delta(d: Long): String = when {
        d > 0 -> "+${compact(d)}"
        d < 0 -> "−${compact(-d)}"
        else -> ""
    }
}

/** The rules in plain words, for "How karma works". Mirrors the core's rules. */
object KarmaRules {
    val doing = listOf(
        "Text post" to "+3, first 5 a day",
        "Media post" to "+4, first 3 a day",
        "Reply" to "+2, first 10 a day",
        "Like" to "+1, first 20 a day",
        "Repost or quote" to "+1, first 5 a day",
        "Active day" to "+2, once a day you do any of the above",
        "New friend" to "+10 when you become friends, once per person",
        "Friend you invited" to "+15 when someone joins with your invite and you're friends, first 3 a day",
        "Profile photo, name" to "+5 each, once",
    )
    val received = listOf(
        "A like on your post" to "+2",
        "A reply" to "+3",
        "A repost or quote" to "+4",
    )
    val notes = listOf(
        "From others, only the first of each kind per person per post counts, and a post earns at most 60.",
        "Nothing counts for actions on your own posts. Unliking or deleting takes the points back.",
        "Days are UTC. Only public, signed actions count, so every phone adds up the same numbers from what it holds.",
        "Tiers: Bronze 0, Silver 100, Gold 500, Platinum 2,000, Diamond 10,000.",
        "Higher tiers write longer posts: 500 characters at Bronze, 750 at Silver, 1,000 at Gold, 1,500 at Platinum and 2,000 at Diamond.",
    )
}
