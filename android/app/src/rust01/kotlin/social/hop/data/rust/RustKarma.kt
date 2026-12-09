package social.hop.data.rust

import social.hop.data.model.Karma
import social.hop.data.model.KarmaBrief
import uniffi.hop.HopNode

/** Older bindings have no karma: zero, and nothing for lists (the pills stay hidden). */
internal object RustKarma {
    fun karma(n: HopNode, feed: String): Karma = Karma.empty(feed)
    fun karmaMany(n: HopNode, feeds: List<String>): List<KarmaBrief> = emptyList()
}
