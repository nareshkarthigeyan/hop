package social.hop.data.model

/**
 * profile (#97): a Jam I can join, as Discover lists it: one in a group I'm in or in a private
 * chat of mine, or a friend's personal Jam (#92). The Jam lane fills these in; Discover only
 * shows them and joins.
 */
data class LiveJam(
    /** The Jam's room. */
    val id: String,
    val title: String,
    /** The track playing now, "Song · Artist"; null while nothing is. */
    val nowPlaying: String?,
    /** Who's in it, host first. */
    val listeners: List<Profile>,
    val host: Profile,
    val kind: LiveJamKind,
    /** The group (or, for [LiveJamKind.Chat], the friend's feed) the Jam is in; empty for a personal Jam. */
    val chatId: String,
    /** The group's name; null for a personal Jam. */
    val groupName: String? = null,
    /** The invite message to join through, for JamManager.join(chatId, inviteId). */
    val inviteId: String,
    /** I started it (0.9.1: my own Jams are listed too, so I can go back into one I left). */
    val mine: Boolean = false,
    /** I'm in it now. */
    val joined: Boolean = false,
)

enum class LiveJamKind {
    Personal,
    Group,
    /** In my private chat with its host (#124). */
    Chat,
}
