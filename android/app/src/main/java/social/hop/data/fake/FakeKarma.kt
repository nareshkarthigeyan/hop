package social.hop.data.fake

import social.hop.data.model.FeedId
import social.hop.data.model.Karma
import social.hop.data.model.KarmaKind
import social.hop.data.model.KarmaLine
import social.hop.data.model.KarmaTier
import social.hop.data.model.MsgId

/**
 * The core's karma rules (hop_store::karma::score) for the demo network, so the
 * pill, the sheet and the animations work without the core. Pure.
 */
internal object FakeKarma {
    const val DAY_MS = 86_400_000L
    const val RECEIVED_CAP_PER_POST = 60

    /** Something the person did. [key] orders actions with equal times. */
    data class Act(val kind: KarmaKind, val ts: Long, val key: String)

    /** Something someone else did to one of the person's posts. */
    data class Received(val kind: KarmaKind, val ts: Long, val post: MsgId, val actor: FeedId)

    fun dayOf(ts: Long): Long = Math.floorDiv(ts, DAY_MS)

    fun score(feed: FeedId, acts: List<Act>, received: List<Received>, now: Long): Karma {
        val today = dayOf(now)
        val lines = sortedMapOf<KarmaKind, Pair<Int, Long>>()
        var todayPoints = 0L
        fun earn(kind: KarmaKind, ts: Long, pts: Long) {
            val (c, p) = lines[kind] ?: (0 to 0L)
            lines[kind] = (c + 1) to (p + pts)
            if (dayOf(ts) == today) todayPoints += pts
        }

        val perDay = HashMap<Pair<Long, KarmaKind>, Int>()
        val activeDays = sortedSetOf<Long>()
        val once = HashSet<KarmaKind>()
        for (a in acts.sortedWith(compareBy<Act>({ it.ts }, { it.key }, { it.kind }))) {
            when {
                a.kind == KarmaKind.Name || a.kind == KarmaKind.ProfilePhoto ->
                    if (once.add(a.kind)) earn(a.kind, a.ts, a.kind.points.toLong())
                a.kind == KarmaKind.Friend -> earn(a.kind, a.ts, a.kind.points.toLong())
                a.kind.dailyCap != null -> {
                    val day = dayOf(a.ts)
                    if (a.kind.activity) activeDays += day
                    val n = perDay[day to a.kind] ?: 0
                    if (n < a.kind.dailyCap) {
                        perDay[day to a.kind] = n + 1
                        earn(a.kind, a.ts, a.kind.points.toLong())
                    }
                }
            }
        }
        for (day in activeDays) earn(KarmaKind.ActiveDay, day * DAY_MS, KarmaKind.ActiveDay.points.toLong())

        val firsts = HashMap<Triple<MsgId, FeedId, KarmaKind>, Long>()
        for (r in received) {
            if (!r.kind.received) continue
            val k = Triple(r.post, r.actor, r.kind)
            firsts[k] = minOf(firsts[k] ?: r.ts, r.ts)
        }
        val perPost = HashMap<MsgId, Int>()
        var receivedTotal = 0L
        val ordered = firsts.entries.sortedWith(
            compareBy({ it.value }, { it.key.first }, { it.key.second }, { it.key.third }),
        )
        for ((k, ts) in ordered) {
            val used = perPost[k.first] ?: 0
            val pts = minOf(k.third.points, RECEIVED_CAP_PER_POST - used)
            if (pts <= 0) continue
            perPost[k.first] = used + pts
            receivedTotal += pts
            earn(k.third, ts, pts.toLong())
        }

        val total = lines.values.sumOf { it.second }
        val tier = KarmaTier.forTotal(total)
        return Karma(
            feed = feed,
            total = total,
            tier = tier,
            breakdown = KarmaKind.entries.mapNotNull { k -> lines[k]?.let { KarmaLine(k, it.first, it.second) } },
            receivedTotal = receivedTotal,
            todayPoints = todayPoints,
            nextTier = tier.next,
            pointsToNext = tier.next?.let { it.threshold - total } ?: 0,
        )
    }
}
