package social.hop.data.rust

import social.hop.data.model.AccountDeletion
import social.hop.data.model.HopException
import uniffi.hop.HopNode

/** Older bindings can't delete an account. */
internal object RustAccount {
    @Suppress("UNUSED_PARAMETER")
    fun delete(n: HopNode, words: String, waitSecs: Int): AccountDeletion =
        throw HopException.Invalid("Deleting your account needs a newer Hop core.")
}
