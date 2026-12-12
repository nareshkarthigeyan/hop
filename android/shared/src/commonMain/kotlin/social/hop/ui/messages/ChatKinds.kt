package social.hop.ui.messages

import social.hop.data.FileShare
import social.hop.data.GameType
import social.hop.data.Money
import social.hop.data.MoneyKind
import social.hop.data.NudgeKind
import social.hop.data.Splits
import social.hop.data.ViewOnce
import social.hop.data.nudgeKind
import social.hop.data.model.ChatAppKind
import social.hop.data.model.ChatItem
import social.hop.data.model.ChatMediaKind
import social.hop.data.model.ChatReply
import social.hop.data.model.FeedId
import social.hop.jam.PlaylistCards
import social.hop.platform.DeviceWords

/**
 * Every kind of thing a chat item can be. [kind] sorts an item into exactly one, and
 * [replyPreview] has a line for each, so a new kind can't be added without its quote.
 */
internal sealed interface ChatKind {
    data object Removed : ChatKind
    data class Text(val text: String) : ChatKind
    /** Photos, GIFs and stickers (keyboard pictures are sent as photos), with any caption. */
    data class Photos(val count: Int, val gif: Boolean, val caption: String?) : ChatKind
    data class Voice(val durationMs: Long) : ChatKind
    /** An attachment of a kind from a later version. */
    data object Attachment : ChatKind
    data class Post(val author: String, val text: String) : ChatKind
    /** A shared post that is a poll. */
    data class Poll(val question: String) : ChatKind
    data class JamInvite(val title: String) : ChatKind
    /** A group line ("Maya added Kenji"). */
    data class Event(val text: String) : ChatKind
    data class Nudge(val kind: NudgeKind, val line: String) : ChatKind
    data class Game(val type: GameType, val status: String) : ChatKind
    data class SharedList(val title: String, val progress: String) : ChatKind
    data class Countdown(val title: String, val emoji: String) : ChatKind
    data object Canvas : ChatKind
    data class ViewOnce(val video: Boolean) : ChatKind
    data class Playlist(val name: String) : ChatKind
    data class Expense(val note: String, val amount: String) : ChatKind
    data class Payment(val amount: String) : ChatKind
    data class File(val name: String, val size: String) : ChatKind
    /** A card this version doesn't draw (from a later version, or one that doesn't read): its first line. */
    data class OtherCard(val title: String) : ChatKind
}

/** What [kind] needs to know about the chat: who I am, names, the other person in a private chat. */
internal data class ChatKindContext(
    val me: FeedId? = null,
    val names: Map<FeedId, String> = emptyMap(),
    /** The other person in a private chat (null in a group). */
    val dm: FeedId? = null,
    val admins: Set<FeedId> = emptySet(),
    /** Their name in a private chat, for "You waved at Aria". */
    val peerName: String? = null,
)

/** One line quoting a chat item: an icon (null for words someone typed) and its summary. */
internal data class ReplyPreview(val icon: String?, val text: String) {
    /** "♟️ Chess · Your move". */
    val line: String get() = if (icon == null) text else "$icon $text"
}

/** The one kind [this] item is. Cards that don't read fall back to their first line, as they are drawn. */
internal fun ChatItem.kind(ctx: ChatKindContext): ChatKind {
    if (removed) return ChatKind.Removed
    event?.let { return ChatKind.Event(it) }
    if (nudge) {
        val k = nudgeKind()
        val name = if (fromMe) ctx.peerName ?: "them" else author.name
        return ChatKind.Nudge(k, if (fromMe) k.myLine(name) else k.theirLine(name))
    }
    jam?.let { return ChatKind.JamInvite(it.title) }
    if (appCard != null) return cardKind(ctx) ?: ChatKind.OtherCard(cardTitle(text.orEmpty()))
    val words = text?.trim().orEmpty()
    sharedPost?.let { p ->
        return ChatPolls.question(p.text)?.let { ChatKind.Poll(it) } ?: ChatKind.Post(p.author.name, p.text)
    }
    media.firstOrNull()?.let { m ->
        return when (m.kind) {
            ChatMediaKind.IMAGE -> ChatKind.Photos(media.size, m.mime == "image/gif", words.ifEmpty { null })
            ChatMediaKind.VOICE -> ChatKind.Voice(m.durationMs)
            else -> ChatKind.Attachment
        }
    }
    return ChatKind.Text(text.orEmpty())
}

/** A card's kind, or null when it doesn't read (it is then drawn as its text). Mirrors the chat's own order. */
private fun ChatItem.cardKind(ctx: ChatKindContext): ChatKind? = when (appCard) {
    MoneyKind.FILE_OFFER -> FileShare.offer(this)?.let { ChatKind.File(it.name, FileShare.size(it.size)) }
    MoneyKind.EXPENSE -> Splits.expense(this)?.let { ChatKind.Expense(it.current.note.trim(), Money.format(it.current.amount, it.current.currency)) }
    MoneyKind.PAYMENT -> Splits.payment(this)?.let { ChatKind.Payment(Money.format(it.amount, it.currency)) }
    ViewOnce.KIND -> ChatKind.ViewOnce(ViewOnce.of(this)?.isVideo == true)
    PlaylistCards.KIND -> PlaylistCards.of(this)?.let { ChatKind.Playlist(it.name) }
    ChatAppKind.CANVAS -> canvasStrokes()?.let { ChatKind.Canvas }
    ChatAppKind.GAME -> game()?.let { ChatKind.Game(it.card.type, it.status(ctx.me, ctx.names, ctx.dm)) }
    ChatAppKind.LIST -> sharedList()?.let { ChatKind.SharedList(it.title, it.progress) }
    ChatAppKind.COUNTDOWN -> countdown(ctx.admins)?.let { ChatKind.Countdown(it.title, it.emoji) }
    else -> null
}

/** A card's text reads as its first line; the rest is for apps that predate it. */
private fun cardTitle(text: String): String = text.substringBefore('\n').trim()

/** The quote for an item. Never more than the words here: a view-once photo stays unseen. */
internal fun ChatKind.replyPreview(): ReplyPreview = when (this) {
    ChatKind.Removed -> ReplyPreview(null, "Message removed")
    is ChatKind.Text -> ReplyPreview(null, text)
    is ChatKind.Photos -> ReplyPreview("📷", caption ?: if (gif) "GIF" else if (count > 1) "$count photos" else "Photo")
    is ChatKind.Voice -> ReplyPreview("🎤", if (durationMs > 0) "Voice message · ${InboxPreview.clock(durationMs)}" else "Voice message")
    ChatKind.Attachment -> ReplyPreview("📎", "Attachment")
    is ChatKind.Post -> ReplyPreview("📝", InboxPreview.postBy(author) + cardTitle(text).let { if (it.isEmpty()) "" else " · $it" })
    is ChatKind.Poll -> ReplyPreview("📊", "Poll · $question")
    is ChatKind.JamInvite -> ReplyPreview("🎧", "Jam · $title")
    is ChatKind.Event -> ReplyPreview(null, text)
    is ChatKind.Nudge -> ReplyPreview(kind.emoji, line)
    is ChatKind.Game -> ReplyPreview(type.emoji, "${type.title} · $status")
    is ChatKind.SharedList -> ReplyPreview("📋", "List · $title · $progress")
    is ChatKind.Countdown -> ReplyPreview(emoji, "Countdown · $title")
    ChatKind.Canvas -> ReplyPreview("🎨", "Live canvas")
    is ChatKind.ViewOnce -> ReplyPreview("①", if (video) "View-once video" else "View-once photo")
    is ChatKind.Playlist -> ReplyPreview("🎵", "Playlist · $name")
    is ChatKind.Expense -> ReplyPreview("🧾", if (note.isEmpty()) "Expense · $amount" else "Expense · $note · $amount")
    is ChatKind.Payment -> ReplyPreview("💸", "Payment · $amount")
    is ChatKind.File -> ReplyPreview("📄", "$name · $size")
    is ChatKind.OtherCard -> ReplyPreview(null, title)
}

/**
 * The quote on a reply: worked out from the original when it is in the chat on this device, else
 * the core's one-line summary (what older apps show), else "Not on this phone/computer".
 */
internal fun ChatReply.preview(original: ChatItem?, ctx: ChatKindContext): ReplyPreview = when {
    removed -> ReplyPreview(null, "Message removed")
    original != null -> original.kind(ctx).replyPreview()
    else -> ReplyPreview(null, text ?: "Not on ${DeviceWords.thisDevice}")
}

/** A shared post that is a poll: its text is the poll as older apps read it (hop-core `poll_fallback_text`). */
internal object ChatPolls {
    private const val TAIL = "\nPoll: vote in Hop 0.4 or later"

    fun question(postText: String): String? {
        if (!postText.trimEnd().endsWith(TAIL)) return null
        return postText.substringBefore("\n\n").trim().takeIf { it.isNotEmpty() }
    }
}

/**
 * The item a swipe on [this] row replies to: the message, card or nudge itself; for a game's
 * pings or a leave, the game's card (moves aren't messages, so a reply quotes the game). Calls,
 * saved Jams and group lines quote nothing.
 */
internal fun ChatRow.replyTarget(byId: Map<String, ChatItem>): ChatItem? = when (this) {
    is ChatRow.Message -> item.takeIf { !pending && !it.removed }
    is ChatRow.System -> item.takeIf { it.nudge && !it.removed }
    is ChatRow.GamePings -> byId[card]?.takeIf { !it.removed }
    is ChatRow.GameLeft -> byId[leave.card]?.takeIf { !it.removed }
    is ChatRow.Call, is ChatRow.Jam, is ChatRow.JamsEnded -> null
}
