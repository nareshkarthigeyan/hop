package social.hop.data.model

/*
 * 0.4 chat: one timeline for private chats and groups. A chat id is the peer's
 * feed id (starts with '@') for a private chat, or the group id (32 hex chars).
 */

object ChatIds {
    fun isGroup(chat: String): Boolean = !chat.startsWith("@")
}

enum class ChatTick {
    /** Only on this phone so far. */
    Pending,
    /** A pub (or another peer) has it: one tick. */
    Sent,
    /** The recipient's phone has it (every member's in a group): two ticks. */
    Delivered,
    /** The recipient opened the chat (every member, in a group; read receipts on). */
    Seen,
}

object ChatMediaKind {
    const val IMAGE = 0
    const val VOICE = 1
}

data class ChatMedia(
    val hash: String,
    /** [ChatMediaKind]; anything else came from a later version. */
    val kind: Int,
    val mime: String,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val size: Int,
    /** Image: a tiny preview. Voice: waveform amplitudes (0..255). */
    val preview: ByteArray,
    val available: Boolean,
) {
    override fun equals(other: Any?) = other is ChatMedia && other.hash == hash && other.available == available
    override fun hashCode() = hash.hashCode() * 31 + available.hashCode()
}

data class ChatMediaInput(
    val kind: Int,
    val data: ByteArray,
    val mime: String,
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Long = 0,
    val preview: ByteArray = ByteArray(0),
) {
    override fun equals(other: Any?) = other === this
    override fun hashCode() = System.identityHashCode(this)
}

data class ChatReaction(val emoji: String, val author: Profile)

data class ChatReply(
    val id: String,
    /** Null when the original isn't on this phone. */
    val author: Profile?,
    val text: String?,
    val removed: Boolean,
)

data class SharedPost(
    val id: MsgId,
    val author: Profile,
    val text: String,
    val ts: Long,
    val imageCount: Int,
    /** Me, someone I follow, or within two hops. False: "From outside your network". */
    val inNetwork: Boolean,
    /** The post is on this phone, so its thread can open. */
    val held: Boolean,
)

data class ChatItem(
    val id: String,
    val author: Profile,
    val fromMe: Boolean,
    val ts: Long,
    /** Null for events and removed messages. */
    val text: String?,
    /** A system line such as "Maya added Kenji". */
    val event: String? = null,
    val reply: ChatReply? = null,
    val media: List<ChatMedia> = emptyList(),
    val sharedPost: SharedPost? = null,
    val edited: Boolean = false,
    val removed: Boolean = false,
    /** One per person (their latest). */
    val reactions: List<ChatReaction> = emptyList(),
    /** My messages only. */
    val tick: ChatTick? = null,
    /** My group messages only: members who have read it (0 with read receipts off). */
    val seenBy: Int = 0,
    /** A nudge (0.6): drawn as a centred system row, no text. */
    val nudge: Boolean = false,
    /** jam: an invitation to listen or watch together. */
    val jam: JamInvite? = null,
    /** A forwarded copy (0.7): drawn with a small "Forwarded" label. */
    val forwarded: Boolean = false,
    /** chat lane: a card of this kind ([ChatAppKind], 30-39); [text] is then the line older apps show. */
    val appCard: Int? = null,
    /** chat lane: app records on this item (card data, moves, list edits, a nudge's kind), oldest first. */
    val apps: List<ChatApp> = emptyList(),
)

/**
 * chat lane: one app record on a chat item. [data] is the feature's JSON; [seq] orders one
 * person's records. Every phone checks records against the feature's own rules when it draws them.
 */
data class ChatApp(
    val author: FeedId,
    val fromMe: Boolean,
    val ts: Long,
    val seq: Long,
    val kind: Int,
    val data: String,
    /** fix091: my records only: how far it got, like a message's tick (null for others' records). */
    val tick: ChatTick? = null,
    /** fix091: my records only: who in the chat has it on their phone. */
    val deliveredTo: List<FeedId> = emptyList(),
    /** fix091: my records only: how many people it is for (1 in a private chat). */
    val recipients: Int = 0,
)

/** chat lane: app record kinds (hop-proto `chat.rs`, "App records"). 30-39 are cards. */
object ChatAppKind {
    const val LIST = 30
    const val COUNTDOWN = 31
    const val GAME = 32
    const val CANVAS = 33
    const val NUDGE_KIND = 40
    const val LIST_OP = 41
    const val COUNTDOWN_EDIT = 42
    const val GAME_MOVE = 43
    const val STROKES = 44
    const val CARD_MAX = 39
    const val MAX_DATA = 4096

    /** money lane: kinds 60-69 are cards too, 70-79 records (see [social.hop.data.MoneyKind]). */
    fun isCard(kind: Int): Boolean = kind in 30..CARD_MAX || kind in 60..69

    /** Any app record kind: 30-49 (chat lane) or 60-79 (money lane). */
    fun isApp(kind: Int): Boolean = kind in 30..49 || kind in 60..79
}

/** chat: the outcome of forwarding to one chat; [error] is null when it was sent. */
data class ChatForwardResult(val chat: String, val error: String? = null)

/** One recipient of my message in message info. Times are when this phone learnt them (ms), if recorded. */
data class ChatReceipt(val person: Profile, val deliveredAt: Long?, val seenAt: Long?)

/**
 * Message info for one of my messages: [seen] read it, [delivered] have it but haven't
 * read it (or keep read receipts off), [waiting] don't have it yet.
 */
data class ChatReceipts(
    val tick: ChatTick,
    val sentAt: Long,
    val seen: List<ChatReceipt>,
    val delivered: List<ChatReceipt>,
    val waiting: List<ChatReceipt>,
)

data class ChatSend(
    val text: String,
    val replyTo: String? = null,
    val media: List<ChatMediaInput> = emptyList(),
    val sharedPostId: MsgId? = null,
) {
    val isPlainText: Boolean get() = replyTo == null && media.isEmpty() && sharedPostId == null
}

/** Inbox line of a chat. */
data class ChatPreview(
    val chat: String,
    val lastText: String?,
    val lastTs: Long?,
    val unread: Int,
    val lastTick: ChatTick?,
    /** What the last message is ([ChatPreviewKind]); older cores say text. */
    val lastKind: Int = ChatPreviewKind.TEXT,
    val lastFromMe: Boolean = false,
    /** Short name of the last message's author ("You" for me). */
    val lastAuthor: String? = null,
    val lastMediaCount: Int = 0,
    val lastDurationMs: Long = 0,
    /** Short name of the author of a shared post. */
    val lastPostAuthor: String? = null,
)

/** [ChatPreview.lastKind] values (the core's `PREVIEW_*`). */
object ChatPreviewKind {
    const val TEXT = 0
    const val PHOTO = 1
    const val VOICE = 2
    const val POST = 3
    const val EVENT = 4
    const val REMOVED = 5
    const val ATTACHMENT = 6
}

object ChatLimits {
    const val VOICE_MAX_MS = 60_000L
    /** Plain bytes of one attachment (the blob limit less the encryption tag). */
    const val MEDIA_MAX_BYTES = 200 * 1024 - 16
    const val MEDIA_PER_MESSAGE = 4
    val QUICK_REACTIONS = listOf("❤️", "😂", "😮", "😢", "🔥", "👍")
}
