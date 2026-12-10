package social.hop.data.model

data class LiveJam(
    val id: String,              // the Jam's room
    val title: String,
    val nowPlaying: String?,     // "Song · Artist"; null while nothing plays
    val listeners: List<Profile>,// host first
    val host: Profile,
    val kind: LiveJamKind,       // Personal or Group
    val chatId: String,          // group id; "" for a personal Jam
    val groupName: String? = null,
    val inviteId: String,        // passed to JamManager.join(chatId, inviteId)
)
enum class LiveJamKind { Personal, Group }
