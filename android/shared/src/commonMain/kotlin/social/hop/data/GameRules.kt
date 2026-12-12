package social.hop.data

import org.json.JSONObject
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatAppKind
import social.hop.data.model.FeedId

/**
 * fix091: one record on a game card (a move, a leave, a ping), parsed.
 *
 * [seq] is its author's feed seq: it orders one person's records exactly. [ts] is the author's
 * clock, which other phones can't trust to order records between people (phones disagree by
 * seconds or minutes). Records sent from 0.9.1 on carry:
 * - "ply": how many moves the game had when its author sent it (chess moves always had it);
 * - "mid": a random id, so a record sent twice (a retry after the app was killed) counts once.
 * Older apps ignore both.
 */
data class GameRec(val author: FeedId, val seq: Long, val ts: Long, val m: JSONObject) {
    val ply: Int? get() = if (m.has("ply")) m.optInt("ply", -1).takeIf { it >= 0 } else null
    val mid: String? get() = m.optString("mid").takeIf { it.isNotEmpty() }
}

/**
 * fix091: the order every phone plays a game's records in.
 *
 * Root cause of "my move vanished": the core hands records over in (author's clock, author, seq)
 * order and the games folded them in that order. When my phone's clock is behind my friend's,
 * my reply to their move gets an earlier time than their move, so every phone (theirs and mine,
 * once it reloads) plays my move before theirs, finds it isn't my turn and drops it. The board
 * showed my piece only while the screen stayed open.
 *
 * Now:
 * - one person's records are taken in the order they sent them (feed seq), whatever their clock;
 * - a record sent twice (same "mid") counts once;
 * - a record with a "ply" ahead of the game waits until the game gets there, and a move whose
 *   ply has passed is dropped (see [fold]). Records without one (from 0.9.0) are played where
 *   their time puts them, as before.
 */
object GameOrder {
    /** The game records on a card, in play order (see the class comment). */
    fun records(apps: List<ChatApp>): List<GameRec> {
        val parsed = apps.filter { it.kind == ChatAppKind.GAME_MOVE }
            .mapNotNull { r -> runCatching { JSONObject(r.data) }.getOrNull()?.let { GameRec(r.author, r.seq, r.ts, it) } }
        return bySender(dedupe(parsed))
    }

    /** Drops a second copy of a record (same author and "mid"), keeping the first sent. */
    fun dedupe(recs: List<GameRec>): List<GameRec> {
        val seen = HashSet<Pair<FeedId, String>>()
        val firstSeq = HashMap<Pair<FeedId, String>, Long>()
        for (r in recs) {
            val k = r.author to (r.mid ?: continue)
            firstSeq[k] = minOf(firstSeq[k] ?: Long.MAX_VALUE, r.seq)
        }
        return recs.filter { r ->
            val k = r.author to (r.mid ?: return@filter true)
            r.seq == firstSeq[k] && seen.add(k)
        }
    }

    /**
     * Keeps where each person's records sit among everyone's, but puts each person's own in the
     * order they sent them: a clock that jumped back between two of my moves can't swap them.
     */
    fun bySender(recs: List<GameRec>): List<GameRec> {
        val sorted = recs.sortedWith(compareBy<GameRec>({ it.ts }, { it.author }, { it.seq }))
        val mine = sorted.groupBy { it.author }.mapValues { (_, v) -> ArrayDeque(v.sortedBy { it.seq }) }
        return sorted.map { mine.getValue(it.author).removeFirst() }
    }

    private val tieBreak = compareBy<GameRec>({ it.ts }, { it.author }, { it.seq })

    /**
     * Plays [recs] (from [records]) from [start]. [ply] is how many moves the state has;
     * [isMove] tells moves from other records; [canMove] is whether a record's author may move
     * now; [apply] plays one record (checking it, as each game's rules do).
     */
    fun <S> fold(
        recs: List<GameRec>,
        start: S,
        ply: (S) -> Int,
        isMove: (GameRec) -> Boolean,
        canMove: (S, GameRec) -> Boolean,
        apply: (S, GameRec) -> S,
    ): S {
        var s = start
        val held = ArrayList<GameRec>()
        fun drain() {
            while (held.isNotEmpty()) {
                val cur = ply(s)
                held.removeAll { isMove(it) && (it.ply ?: 0) < cur }
                val next = held.filter { r -> (r.ply ?: 0) <= cur && (!isMove(r) || canMove(s, r)) }.minWithOrNull(tieBreak) ?: return
                held.remove(next)
                s = apply(s, next)
            }
        }
        for (r in recs) {
            val p = r.ply
            val cur = ply(s)
            when {
                // Sent after moves this phone hasn't played yet: wait for them.
                p != null && p > cur -> held += r
                // A move for a turn that has passed (sent twice, or the other side was taken).
                p != null && p < cur && isMove(r) -> Unit
                else -> s = apply(s, r)
            }
            drain()
        }
        return s
    }

    /** A fresh "mid". */
    fun newMid(): String = java.util.UUID.randomUUID().toString().replace("-", "").take(16)
}

/**
 * fix091: one game of each kind per chat, and games nobody has touched in a while.
 *
 * Two people can start the same game at nearly the same moment (each phone didn't have the
 * other's card yet). Every phone settles it the same way, from the cards and records alone:
 * - Cards are taken oldest first (card time, then id). A card is a duplicate of an earlier card
 *   of the same game that was still going, and not stale, when the later one was started, as
 *   long as nobody but the later card's creator has played in it. Hop Words: every card for the
 *   same day and the same content set is one game.
 * - A duplicate shows as a short note that opens the game it lost to. Its records stay in
 *   everyone's feed. For Hop Words they count in the surviving game (same word, so a guess made in
 *   either card counts). For the other games, only the duplicate's creator can have played in it
 *   (otherwise it isn't a duplicate): tic-tac-toe, Connect Four and chess continue in the other
 *   game from its own position; a trivia round's answers stay in the duplicate.
 * - Once someone other than its creator plays in a later card, it is a game of its own: a move
 *   is never taken back.
 *
 * Stale: a game still going with nothing played for [staleAfter] (3 days; chess, 7). Opening it,
 * or starting another of the same game, asks to continue it or abandon it (the usual leave or
 * resign record) and start a new one. A stale game never makes a newer card a duplicate.
 */
object GameSessions {
    const val DAY = 24L * 60 * 60 * 1000

    fun staleAfter(type: GameType): Long? = when (type) {
        GameType.TTT, GameType.C4, GameType.TRIVIA -> 3 * DAY
        GameType.CHESS -> 7 * DAY
        GameType.WORDS -> null
    }

    /** What the session rules need of a game card. Build with [of]. */
    data class Card(
        val id: String,
        val creator: FeedId,
        val ts: Long,
        val card: GameCard,
        val apps: List<ChatApp>,
        /** Is the game going, given only the records up to a time? */
        val goingAt: (Long) -> Boolean,
    ) {
        val type: GameType get() = card.type

        /** When something was last played on it, up to [t] (pings don't count). */
        fun lastPlayedAt(t: Long = Long.MAX_VALUE): Long =
            maxOf(ts, GameOrder.records(apps).filter { it.ts <= t && !GameRecords.isPing(it.m) }.maxOfOrNull { it.ts } ?: ts)

        /** Has anyone but its creator played (moved, guessed, answered or left) in it? */
        val othersPlayed: Boolean get() = GameOrder.records(apps).any { it.author != creator && !GameRecords.isPing(it.m) }

        fun staleAt(now: Long): Boolean = staleAfter(type)?.let { goingAt(Long.MAX_VALUE) && now - lastPlayedAt() >= it } ?: false
    }

    private val order = compareBy<Card>({ it.ts }, { it.id })

    /** Each duplicate card's id → the id of the card it continues in. */
    fun duplicates(cards: List<Card>): Map<String, String> {
        val out = HashMap<String, String>()
        val live = ArrayList<Card>()
        for (x in cards.sortedWith(order)) {
            val winner = live.firstOrNull { y ->
                y.type == x.type && if (x.type == GameType.WORDS) {
                    // The content version is part of the key: two cards for the same day from
                    // different content sets have different answers, so folding them into one
                    // game would replay every guess against the wrong word.
                    y.card.day == x.card.day && y.card.content == x.card.content
                } else {
                    !x.othersPlayed && y.goingAt(x.ts) && staleAfter(y.type)?.let { x.ts - y.lastPlayedAt(x.ts) < it } != false
                }
            }
            if (winner != null) out[x.id] = winner.id else live += x
        }
        return out
    }

    /**
     * The game of [type] going in the chat (not a duplicate), the newest if there are several
     * from older versions. Hop Words: the card for [wordsDay] playing [wordsContent], since a
     * card of another content set is a different word and so a different game.
     */
    fun going(cards: List<Card>, type: GameType, wordsDay: Long? = null, wordsContent: Int = 1): Card? {
        val dups = duplicates(cards)
        return cards.filter {
            it.type == type && it.id !in dups &&
                if (type == GameType.WORDS) it.card.day == wordsDay && it.card.content == wordsContent else it.goingAt(Long.MAX_VALUE)
        }.maxWithOrNull(order)
    }
}

/** fix091: how far my newest move on a game got, like a message's ticks. */
sealed interface MoveState {
    /** Still on this phone (being written, or waiting for a connection). */
    data object Sending : MoveState

    /** The core refused it: shown with Retry. */
    data class Failed(val mid: String, val error: String?) : MoveState

    /** A pub or another phone has it, not yet the people it's for. */
    data object Sent : MoveState

    /** On [to]'s phones, out of [of] people (1 in a private chat). */
    data class Delivered(val to: List<FeedId>, val of: Int) : MoveState

    /** Everyone it's for opened the chat after it arrived (read receipts on). */
    data object Seen : MoveState
}

object GameDelivery {
    /** My newest record on [card] that isn't a ping: what it carries, and how far it got. */
    fun mine(card: String, apps: List<ChatApp>, outbox: List<GameOutbox.Entry>): MoveState? {
        val queued = outbox.filter { it.card == card && !isPing(it.data) }
        queued.lastOrNull { it.failed }?.let { return MoveState.Failed(it.mid, it.error) }
        if (queued.isNotEmpty()) return MoveState.Sending
        val last = apps.filter { it.fromMe && it.kind == ChatAppKind.GAME_MOVE && !isPing(it.data) }.maxByOrNull { it.seq } ?: return null
        return when (last.tick) {
            // A backend that doesn't track delivery: nothing to show.
            null -> null
            social.hop.data.model.ChatTick.Pending -> MoveState.Sending
            social.hop.data.model.ChatTick.Sent -> if (last.deliveredTo.isEmpty()) MoveState.Sent else MoveState.Delivered(last.deliveredTo, last.recipients)
            social.hop.data.model.ChatTick.Delivered -> MoveState.Delivered(last.deliveredTo, last.recipients)
            social.hop.data.model.ChatTick.Seen -> MoveState.Seen
        }
    }

    /** Has [who] (null: anyone it's for) got my newest move? */
    fun reached(state: MoveState?, who: FeedId?): Boolean = when (state) {
        null, MoveState.Seen -> true
        is MoveState.Delivered -> if (who == null) state.to.isNotEmpty() else who in state.to
        else -> false
    }

    /** The words for [state]: "Sending", "Sent", "Delivered", "Delivered to 1 of 3", "Seen". */
    fun label(state: MoveState): String = when (state) {
        MoveState.Sending -> "Sending"
        is MoveState.Failed -> "Not sent"
        MoveState.Sent -> "Sent"
        is MoveState.Delivered -> if (state.of > 1) "Delivered to ${state.to.size} of ${state.of}" else "Delivered"
        MoveState.Seen -> "Seen"
    }

    private fun isPing(data: String) = runCatching { GameRecords.isPing(JSONObject(data)) }.getOrDefault(false)
}
