package social.hop.data.model

/** account: what "Delete account" did (the core's `AccountDeletion`). */
data class AccountDeletion(
    /** Posts (with replies and quotes) and reposts deleted. */
    val postsDeleted: Int,
    val likesRemoved: Int,
    val unfollowed: Int,
    /** Connected phones and pubs that were sent everything before the wait ran out; 0 offline. */
    val peersReached: Int,
    /** The identity, database and images are gone from this phone. */
    val wiped: Boolean,
)

/** Backup-word input as people type or paste it: lower case, single spaces. */
object BackupWords {
    const val COUNT = 24

    fun normalise(text: String): String = text.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    fun count(text: String): Int = normalise(text).let { if (it.isEmpty()) 0 else it.split(' ').size }
}
