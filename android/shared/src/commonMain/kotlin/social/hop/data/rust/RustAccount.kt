package social.hop.data.rust

import social.hop.data.model.AccountDeletion
import uniffi.hop.HopNode

/** account: delete account over the bindings. */
internal object RustAccount {
    fun delete(n: HopNode, words: String, waitSecs: Int): AccountDeletion {
        val d = n.deleteAccount(words, waitSecs.coerceIn(0, 30).toUInt())
        return AccountDeletion(
            postsDeleted = d.postsDeleted.toInt(),
            likesRemoved = d.likesRemoved.toInt(),
            unfollowed = d.unfollowed.toInt(),
            peersReached = d.peersReached.toInt(),
            wiped = d.wiped,
        )
    }
}
