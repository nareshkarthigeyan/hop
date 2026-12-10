package social.hop.data

import social.hop.data.model.ChatMedia
import social.hop.data.model.ChatTick
import social.hop.data.model.FeedId
import social.hop.data.model.SharedPost

/**
 * The chat resolution rules of hop-store (`chat.rs`), in Kotlin, for demo mode and tests:
 * - an edit or unsend only counts from the target's own author;
 * - the newest edit (by the author's feed seq) wins; an unsend is final;
 * - one reaction per person per message: their newest wins, and "" removes it;
 * - annotations whose target is unknown are ignored;
 * - chat lane: app records attach to their target (never an event); a card record makes the
 *   target a card only from its author and only on a message (the first by seq names the kind).
 */
object ChatResolver {

    sealed interface Body {
        data class Text(val text: String) : Body
        data class Event(val text: String) : Body
        data class Message(
            val text: String,
            val replyTo: String? = null,
            val media: List<ChatMedia> = emptyList(),
            val sharedPost: SharedPost? = null,
        ) : Body
        data class Reaction(val target: String, val emoji: String) : Body
        data class Edit(val target: String, val text: String) : Body
        data class Unsend(val target: String) : Body
        /** 0.6: a nudge, a row of its own with no text. */
        data object Nudge : Body
        /** jam: an invitation to a Jam room. */
        data class JamInvite(val room: String, val title: String, val host: FeedId) : Body
        /** jam: that room is over (from whoever hosted it last). */
        data class JamEnded(val room: String) : Body
        /** 0.7: my message [target] is a forwarded copy (only its author's label counts). */
        data class Forwarded(val target: String) : Body
        /** chat lane: an app record about [target]. */
        data class App(val target: String, val kind: Int, val data: String) : Body
    }

    /** jam: the invite an item carries. */
    data class JamCard(val room: String, val title: String, val host: FeedId, val ended: Boolean = false)

    /** [seq]: the author's feed seq (orders one person's annotations). */
    data class Entry(val id: String, val author: FeedId, val seq: Long, val ts: Long, val body: Body)

    data class Resolved(
        val id: String,
        val author: FeedId,
        val seq: Long,
        val ts: Long,
        val text: String?,
        val event: String?,
        val replyTo: String?,
        val media: List<ChatMedia>,
        val sharedPost: SharedPost?,
        val edited: Boolean,
        val removed: Boolean,
        /** Latest non-empty reaction per person, oldest first. */
        val reactions: List<Pair<FeedId, String>>,
        val nudge: Boolean = false,
        /** jam: a Jam invite. */
        val jam: JamCard? = null,
        /** 0.7: labelled "Forwarded" by its author. */
        val forwarded: Boolean = false,
        /** chat lane: a card of this kind. */
        val appCard: Int? = null,
        /** chat lane: records on it, by (ts, author, seq). */
        val apps: List<AppRec> = emptyList(),
    )

    /** chat lane: one app record. */
    data class AppRec(val author: FeedId, val seq: Long, val ts: Long, val kind: Int, val data: String)

    fun resolve(entries: List<Entry>): List<Resolved> {
        val base = ArrayList<Resolved>()
        val notes = ArrayList<Entry>()
        for (e in entries) {
            fun item(text: String?, event: String?, reply: String?, media: List<ChatMedia>, post: SharedPost?) =
                Resolved(e.id, e.author, e.seq, e.ts, text, event, reply, media, post, edited = false, removed = false, reactions = emptyList())
            when (val b = e.body) {
                is Body.Text -> base += item(b.text, null, null, emptyList(), null)
                is Body.Event -> base += item(null, b.text, null, emptyList(), null)
                is Body.Message -> base += item(b.text, null, b.replyTo, b.media, b.sharedPost)
                is Body.Nudge -> base += item(null, null, null, emptyList(), null).copy(nudge = true)
                is Body.JamInvite -> base += item(null, null, null, emptyList(), null).copy(jam = JamCard(b.room, b.title, b.host))
                else -> notes += e
            }
        }
        base.sortWith(compareBy<Resolved>({ it.ts }, { it.author }, { it.seq }))
        val index = HashMap<String, Int>()
        base.forEachIndexed { i, r -> index[r.id] = i }
        // (target index, reactor) -> (seq, emoji)
        val reactions = HashMap<Pair<Int, FeedId>, Pair<Long, String>>()
        for (n in notes.sortedWith(compareBy({ it.author }, { it.seq }))) {
            when (val b = n.body) {
                is Body.Edit -> index[b.target]?.let { i ->
                    val t = base[i]
                    if (t.author == n.author && t.event == null && !t.removed && !t.nudge) base[i] = t.copy(text = b.text, edited = true)
                }
                is Body.Unsend -> index[b.target]?.let { i ->
                    val t = base[i]
                    if (t.author == n.author && t.event == null) base[i] = t.copy(removed = true)
                }
                is Body.Reaction -> index[b.target]?.let { i ->
                    if (base[i].event == null) {
                        val key = i to n.author
                        val old = reactions[key]
                        if (old == null || n.seq >= old.first) reactions[key] = n.seq to b.emoji
                    }
                }
                // Whoever hosted last ends the room, so anyone's "ended" counts.
                is Body.JamEnded -> base.forEachIndexed { i, t ->
                    if (t.jam?.room == b.room) base[i] = t.copy(jam = t.jam.copy(ended = true))
                }
                is Body.Forwarded -> index[b.target]?.let { i ->
                    val t = base[i]
                    if (t.author == n.author && t.event == null && !t.nudge && t.jam == null) base[i] = t.copy(forwarded = true)
                }
                is Body.App -> index[b.target]?.let { i ->
                    val t = base[i]
                    if (t.event == null) {
                        val card = b.kind <= social.hop.data.model.ChatAppKind.CARD_MAX && t.appCard == null &&
                            t.author == n.author && !t.nudge && t.jam == null
                        base[i] = t.copy(
                            appCard = if (card) b.kind else t.appCard,
                            apps = t.apps + AppRec(n.author, n.seq, n.ts, b.kind, b.data),
                        )
                    }
                }
                else -> {}
            }
        }
        val perItem = HashMap<Int, MutableList<Triple<Long, FeedId, String>>>()
        for ((key, v) in reactions) {
            if (v.second.isNotEmpty()) perItem.getOrPut(key.first) { ArrayList() } += Triple(v.first, key.second, v.second)
        }
        for ((i, list) in perItem) {
            base[i] = base[i].copy(reactions = list.sortedWith(compareBy({ it.first }, { it.second })).map { it.second to it.third })
        }
        return base.map { r ->
            if (r.removed) {
                r.copy(text = null, edited = false, replyTo = null, media = emptyList(), sharedPost = null, reactions = emptyList(), jam = null, forwarded = false, appCard = null, apps = emptyList())
            } else if (r.apps.size > 1) {
                r.copy(apps = r.apps.sortedWith(compareBy<AppRec>({ it.ts }, { it.author }, { it.seq })))
            } else {
                r
            }
        }
    }

    /** What a peer holds ([seq]) and has seen ([seen]) of my feed. */
    data class Ack(val seq: Long = 0, val seen: Long = 0)

    /**
     * Tick of my message at [seq] for [recipients] (one person, or every other group member).
     * [receipts]: my read-receipts setting; they are mutual, so with mine off "Seen" shows as delivered.
     */
    fun tick(seq: Long, recipients: List<FeedId>, acks: Map<FeedId, Ack>, receipts: Boolean = true): ChatTick {
        fun get(p: FeedId) = acks[p] ?: Ack()
        if (recipients.isNotEmpty()) {
            if (recipients.size == 1 && get(recipients[0]).seen >= seq) return if (receipts) ChatTick.Seen else ChatTick.Delivered
            if (recipients.all { get(it).seq >= seq || get(it).seen >= seq }) return ChatTick.Delivered
        }
        return if (acks.values.any { it.seq >= seq }) ChatTick.Sent else ChatTick.Pending
    }

    /** A one-line summary of an item, as the inbox and reply quotes show it. */
    fun summary(r: Resolved): String = when {
        r.removed -> "Message removed"
        r.event != null -> r.event
        r.nudge -> "Nudge"
        r.jam != null -> "Started a Jam: ${r.jam.title}"
        r.appCard != null -> r.text.orEmpty().lineSequence().first().trim()
        !r.text.isNullOrBlank() -> r.text
        r.media.isNotEmpty() -> when (r.media.first().kind) {
            0 -> if (r.media.size > 1) "${r.media.size} photos" else "Photo"
            1 -> "Voice message"
            else -> "Attachment"
        }
        r.sharedPost != null -> "Shared a post"
        else -> r.text.orEmpty()
    }
}
