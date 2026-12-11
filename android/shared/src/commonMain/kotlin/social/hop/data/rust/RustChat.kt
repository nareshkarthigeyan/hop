package social.hop.data.rust

import social.hop.data.model.ChatItem
import social.hop.data.model.ChatMedia
import social.hop.data.model.ChatPreview
import social.hop.data.model.ChatReceipt
import social.hop.data.model.ChatReceipts
import social.hop.data.model.ChatReaction
import social.hop.data.model.ChatReply
import social.hop.data.model.ChatSend
import social.hop.data.model.ChatTick
import social.hop.data.model.SharedPost
import uniffi.hop.HopNode
import uniffi.hop.ChatItemView as CoreItem
import uniffi.hop.ChatMediaInput as CoreMediaInput
import uniffi.hop.ChatSendInput as CoreSend
import uniffi.hop.ChatTick as CoreTick

/** The 0.4 chat API over the uniffi `HopNode` (docs/ARCHITECTURE.md "Chat (0.4)"). */
internal object RustChat {
    const val AVAILABLE = true

    fun messages(n: HopNode, chat: String, limit: Int): List<ChatItem> =
        n.chatMessages(chat, limit.coerceAtLeast(1).toUInt()).map { it.toApp(chat) }

    fun send(n: HopNode, chat: String, input: ChatSend): ChatItem = n.chatSend(
        chat,
        CoreSend(
            text = input.text,
            replyTo = input.replyTo,
            media = input.media.map {
                CoreMediaInput(
                    kind = it.kind.toUByte(),
                    data = it.data,
                    mime = it.mime,
                    width = it.width.toUShort(),
                    height = it.height.toUShort(),
                    durationMs = it.durationMs.toUInt(),
                    preview = it.preview,
                )
            },
            sharedPostId = input.sharedPostId,
        ),
    ).toApp(chat)

    fun react(n: HopNode, chat: String, id: String, emoji: String) = n.chatReact(chat, id, emoji)
    fun edit(n: HopNode, chat: String, id: String, text: String) = n.chatEdit(chat, id, text)
    fun unsend(n: HopNode, chat: String, id: String) = n.chatUnsend(chat, id)
    fun forward(n: HopNode, chat: String, id: String, to: List<String>): List<social.hop.data.model.ChatForwardResult> =
        n.chatForward(chat, id, to).map { social.hop.data.model.ChatForwardResult(it.chat, it.error) }
    fun setHidden(n: HopNode, feeds: Set<String>) = n.setChatHidden(feeds.toList())
    fun media(n: HopNode, hash: String): ByteArray? = n.chatMedia(hash)
    fun fetchMedia(n: HopNode, hash: String) = n.fetchChatMedia(hash)
    fun previews(n: HopNode): List<ChatPreview> = n.chatPreviews().map {
        ChatPreview(
            it.chat, it.lastText, it.lastTs, it.unread.toInt(), it.lastTick?.toApp(),
            lastKind = it.lastKind.toInt(),
            lastFromMe = it.lastFromMe,
            lastAuthor = it.lastAuthor,
            lastMediaCount = it.lastMediaCount.toInt(),
            lastDurationMs = it.lastDurationMs.toLong(),
            lastPostAuthor = it.lastPostAuthor,
        )
    }
    fun unreadTotal(n: HopNode, exclude: Set<String>): Int? = n.chatUnreadTotal(exclude.toList()).toInt()
    fun receipts(n: HopNode, chat: String, id: String): ChatReceipts = n.chatItemReceipts(chat, id).let { r ->
        fun list(v: List<uniffi.hop.ChatReceiptView>) = v.map { ChatReceipt(it.person.toApp(), it.deliveredAt, it.seenAt) }
        ChatReceipts(r.tick.toApp(), r.sentAt, list(r.seen), list(r.delivered), list(r.waiting))
    }
    fun setReadReceipts(n: HopNode, on: Boolean) = n.setReadReceipts(on)
    fun readReceipts(n: HopNode): Boolean = n.readReceipts()
    fun typing(n: HopNode, chat: String) { n.chatTyping(chat) }
    fun cardSend(n: HopNode, chat: String, kind: Int, text: String, data: String): ChatItem =
        n.chatCardSend(chat, kind.toUByte(), text, data.toByteArray()).toApp(chat)
    fun viewOnceSend(n: HopNode, chat: String, media: ByteArray, details: String): ChatItem =
        n.chatViewOnceSend(chat, social.hop.data.ViewOnce.fallback(), media, details.toByteArray()).toApp(chat).also { media.fill(0) }
    fun viewOnceHeld(n: HopNode, hash: String): Boolean = n.viewOnceHeld(hash)
    fun viewOnceFetch(n: HopNode, hash: String, size: Int, author: String) = n.viewOnceFetch(hash, size.toUInt(), author)
    fun viewOnceOpen(n: HopNode, hash: String, key: ByteArray): ByteArray? = n.viewOnceOpen(hash, key)
    fun viewOnceForget(n: HopNode, hash: String) { n.viewOnceForget(hash) }
    /** chat lane (#121): a view-once record's bytes carry a binary key; the app reads it as JSON. */
    fun appData(kind: Int, data: ByteArray): String =
        if (kind == social.hop.data.ViewOnce.KIND) social.hop.data.ViewOnce.recordJson(data).also { data.fill(0) } else data.decodeToString()
    fun appSend(n: HopNode, chat: String, target: String, kind: Int, data: String) =
        n.chatAppSend(chat, target, kind.toUByte(), data.toByteArray())

    private fun CoreTick.toApp(): ChatTick = when (this) {
        CoreTick.PENDING -> ChatTick.Pending
        CoreTick.SENT -> ChatTick.Sent
        CoreTick.DELIVERED -> ChatTick.Delivered
        CoreTick.SEEN -> ChatTick.Seen
    }

    private fun CoreItem.toApp(chat: String) = ChatItem(
        id = id,
        author = author.toApp(),
        fromMe = fromMe,
        ts = ts,
        text = text,
        event = event,
        reply = reply?.let { ChatReply(it.id, it.author?.toApp(), it.text, it.removed) },
        media = media.map {
            ChatMedia(
                hash = it.hash,
                kind = it.kind.toInt(),
                mime = it.mime,
                width = it.width.toInt(),
                height = it.height.toInt(),
                durationMs = it.durationMs.toLong(),
                size = it.size.toInt(),
                preview = it.preview,
                available = it.available,
            )
        },
        sharedPost = sharedPost?.let {
            SharedPost(it.id, it.author.toApp(), it.text, it.ts, it.imageCount.toInt(), it.inNetwork, it.held)
        },
        edited = edited,
        removed = removed,
        reactions = reactions.map { ChatReaction(it.emoji, it.author.toApp()) },
        tick = tick?.toApp(),
        seenBy = seenBy.toInt(),
        nudge = nudge,
        jam = RustJam.invite(jam, chat),
        forwarded = forwarded,
        appCard = appCard?.toInt(),
        apps = apps.map { social.hop.data.model.ChatApp(it.authorFeed, it.fromMe, it.ts, it.seq.toLong(), it.kind.toInt(), appData(it.kind.toInt(), it.data), it.tick?.toApp(), it.deliveredTo, it.recipients.toInt()) },
    )
}
