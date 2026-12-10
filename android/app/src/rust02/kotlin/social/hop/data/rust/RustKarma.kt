package social.hop.data.rust

import social.hop.data.model.Karma
import social.hop.data.model.KarmaBrief
import social.hop.data.model.KarmaChanged
import social.hop.data.model.KarmaKind
import social.hop.data.model.KarmaLine
import social.hop.data.model.KarmaTier
import uniffi.hop.HopNode
import uniffi.hop.HopEvent as CoreEvent
import uniffi.hop.KarmaKind as CoreKind
import uniffi.hop.KarmaTier as CoreTier

/** Karma over the bindings. */
internal object RustKarma {
    fun karma(n: HopNode, feed: String): Karma {
        val v = n.karma(feed)
        return Karma(
            feed = v.feed,
            total = v.total.toLong(),
            tier = v.tier.toApp(),
            breakdown = v.breakdown.map { KarmaLine(it.kind.toApp(), it.count.toInt(), it.points.toLong()) },
            receivedTotal = v.receivedTotal.toLong(),
            todayPoints = v.todayPoints.toLong(),
            nextTier = v.nextTier?.toApp(),
            pointsToNext = v.pointsToNext.toLong(),
        )
    }

    fun karmaMany(n: HopNode, feeds: List<String>): List<KarmaBrief> =
        n.karmaMany(feeds).map { KarmaBrief(it.feed, it.total.toLong(), it.tier.toApp()) }

    fun event(e: CoreEvent.KarmaChanged) =
        KarmaChanged(e.total.toLong(), e.previous.toLong(), e.tier.toApp(), e.previousTier.toApp())

    private fun CoreTier.toApp(): KarmaTier = when (this) {
        CoreTier.BRONZE -> KarmaTier.Bronze
        CoreTier.SILVER -> KarmaTier.Silver
        CoreTier.GOLD -> KarmaTier.Gold
        CoreTier.PLATINUM -> KarmaTier.Platinum
        CoreTier.DIAMOND -> KarmaTier.Diamond
    }

    private fun CoreKind.toApp(): KarmaKind = when (this) {
        CoreKind.TEXT_POST -> KarmaKind.TextPost
        CoreKind.MEDIA_POST -> KarmaKind.MediaPost
        CoreKind.REPLY -> KarmaKind.Reply
        CoreKind.LIKE -> KarmaKind.Like
        CoreKind.SHARE -> KarmaKind.Share
        CoreKind.ACTIVE_DAY -> KarmaKind.ActiveDay
        CoreKind.FRIEND -> KarmaKind.Friend
        CoreKind.INVITED_FRIEND -> KarmaKind.InvitedFriend
        CoreKind.PROFILE_PHOTO -> KarmaKind.ProfilePhoto
        CoreKind.NAME -> KarmaKind.Name
        CoreKind.LIKE_RECEIVED -> KarmaKind.LikeReceived
        CoreKind.REPLY_RECEIVED -> KarmaKind.ReplyReceived
        CoreKind.SHARE_RECEIVED -> KarmaKind.ShareReceived
    }
}
