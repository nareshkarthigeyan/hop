package social.hop.ui.backup

import social.hop.platform.PlatformActivity
import social.hop.platform.PlatformContext

/**
 * Keeping the backup words somewhere other than paper: the system password manager (Android 14+,
 * Credential Manager) or the clipboard.
 */
expect object WordsVault {
    /** What saving to a password manager came to. */
    enum class Outcome { Saved, Cancelled, Failed }

    val available: Boolean

    /** Saves the words as a password entry. The password manager shows its own confirmation. */
    suspend fun save(activity: PlatformActivity, handle: String, words: List<String>): Outcome

    /** Lets the user pick saved words from their password manager; null if they cancel or there are none. */
    suspend fun load(activity: PlatformActivity): String?

    /** Copies the words (marked sensitive where the system can) and clears them after [clearAfterMs]. */
    fun copy(context: PlatformContext, words: List<String>, clearAfterMs: Long = 60_000)
}
