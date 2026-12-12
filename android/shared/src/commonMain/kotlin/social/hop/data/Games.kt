package social.hop.data

import org.json.JSONObject
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatAppKind
import social.hop.data.model.FeedId

/** chat lane (#104): the games a chat can play. */
enum class GameType(val id: String, val title: String, val emoji: String, val blurb: String) {
    TTT("ttt", "Tic-tac-toe", "❌", "Three in a row"),
    C4("c4", "Connect Four", "🔴", "Four in a row, drop by drop"),
    WORDS("words", "Hop Words", "🟩", "Today's five-letter word"),
    TRIVIA("trivia", "Trivia", "🧠", "Five quick questions"),
    CHESS("chess", "Chess", "♟️", "Take your time, move by move"),
    ;

    /** The text older apps show for the card (its first line is the card's title in the inbox). */
    fun fallback(name: String): String = when (this) {
        TTT -> "$name started a game of tic-tac-toe"
        C4 -> "$name started a game of Connect Four"
        WORDS -> "$name is playing Hop Words"
        TRIVIA -> "$name started a trivia round"
        CHESS -> "$name started a game of chess"
    } + "\nUpdate Hop to play"

    companion object {
        /**
         * The game a move, ping or leave record names. Those records carry the base id whatever
         * content the card plays, so this matches base ids only and a card's own id goes through
         * [GameCard.decode].
         */
        fun of(id: String?): GameType? = entries.firstOrNull { it.id == id }
    }
}

/**
 * A game card's wire id, which carries its content version. Older apps know only the content-1
 * ids, so a content-2 card reads as unknown there and shows "Update Hop to play" instead of
 * playing a different word or different questions.
 */
private data class Wire(val id: String, val type: GameType, val content: Int)

/**
 * Every card id Hop reads. Content 1 is each game's base id, so it is derived from [GameType]
 * and can never drift from what 0.9.1 sends; a later content version is a new id, listed here.
 * Only Hop Words and trivia have content at all.
 */
private val WIRES: List<Wire> =
    GameType.entries.map { Wire(it.id, it, 1) } + listOf(
        Wire("words2", GameType.WORDS, 2),
        Wire("trivia2", GameType.TRIVIA, 2),
    )

private val WIRE_BY_ID: Map<String, Wire> = WIRES.associateBy { it.id }

private val WIRE_BY_GAME: Map<Pair<GameType, Int>, Wire> = WIRES.associateBy { it.type to it.content }

/**
 * A game card's settings: its type, and for the day's word or a trivia round, which ones.
 * Everything else comes from the moves, checked on every phone.
 */
data class GameCard(
    val type: GameType,
    val day: Long = 0,
    val seed: Long = 0,
    /** Chess: does the creator play white, and the time per move (0: none). */
    val creatorWhite: Boolean = true,
    val perMove: Long = 0,
    /** Which content set the card plays: 1 the lists frozen in code, 2 the bundled files. */
    val content: Int = 1,
) {
    /** The id this card goes on the wire as, which carries its [content]. */
    val wireId: String get() = (WIRE_BY_GAME[type to content] ?: error("$type has no content $content")).id

    fun encode(): String = JSONObject().put("g", wireId).apply {
        // The house convention, as the playlist card and the file offer use it (docs/PROTOCOL.md).
        // Content 1 writes no "v", so its card stays what it has always been, byte for byte.
        if (content > 1) put("v", content)
        if (type == GameType.WORDS) put("day", day)
        if (type == GameType.TRIVIA) put("seed", seed)
        if (type == GameType.CHESS) put("cw", creatorWhite).put("tc", perMove)
    }.toString()

    companion object {
        /**
         * The content a new card of [type] plays: the newest [WIRES] has for it. Reading an id
         * and writing it are separate decisions, which is why this is not [WIRE_BY_ID]: Hop reads
         * every id in the table from the day the id exists, so a friend's newer card is never
         * mistaken for an old one, and starts writing a new one only once its data ships.
         */
        fun newContent(type: GameType): Int = WIRES.filter { it.type == type }.maxOf { it.content }

        fun decode(data: String): GameCard? {
            val o = runCatching { JSONObject(data) }.getOrNull() ?: return null
            // The id is the gate. A version field alone would not be: 0.9.1 reads every field
            // with optLong/optString, so it ignores an unknown "v" and would play a content-2
            // card off its own 40 questions or its own 652 words.
            val w = WIRE_BY_ID[o.optString("g")] ?: return null
            // So "v" is the convention, not the authority. A card whose "v" disagrees with its
            // id is malformed or hostile, and one with an id this Hop doesn't know is from a
            // later version: both read as unplayable and show their text.
            if (o.has("v") && o.optInt("v", 0) != w.content) return null
            val tc = o.optLong("tc", 0L).takeIf { it == 0L || it == ChessGame.DAY } ?: 0L
            return GameCard(w.type, o.optLong("day", 0L), o.optLong("seed", 0L), o.optBoolean("cw", true), tc, w.content)
        }

        /** The card on a game item by [creator], from its records. */
        fun of(creator: FeedId, apps: List<ChatApp>): GameCard? =
            apps.firstOrNull { it.kind == ChatAppKind.GAME && it.author == creator }?.let { decode(it.data) }
    }
}

/**
 * #124: records on a game card that aren't moves. A ping ({"ping": true, "next": feed, or "*"
 * for whoever wants to play}) nudges someone to play; a leave ({"leave": true}) takes the author
 * out of the game. Older apps ignore both when they play the moves (a ping's "next" still gets
 * them the usual "your move" alert).
 */
object GameRecords {
    /** Anyone in the chat ("next" of an invite to play). */
    const val ANYONE = "*"

    fun ping(type: GameType, next: FeedId?): JSONObject = JSONObject().put("g", type.id).put("ping", true).put("next", next ?: ANYONE)

    fun leave(type: GameType): JSONObject = JSONObject().put("g", type.id).put("leave", true)

    /** fix091: what every record I send carries: a "mid", and for turn games the "ply" it was made at. */
    fun stamp(m: JSONObject, ply: Int?): JSONObject = m.apply {
        if (!has("mid")) put("mid", GameOrder.newMid())
        if (ply != null && !has("ply")) put("ply", ply)
    }

    fun isPing(m: JSONObject): Boolean = m.optBoolean("ping")

    fun isLeave(m: JSONObject): Boolean = m.optBoolean("leave")
}

/** A chess game's records with their times, in play order ([GameOrder]). */
internal fun chessMoves(apps: List<ChatApp>): List<GameRec> = GameOrder.records(apps)

/** The records of a game (its [ChatAppKind.GAME_MOVE] records), in the order every phone plays them ([GameOrder]). */
internal fun gameMoves(apps: List<ChatApp>): List<Pair<FeedId, JSONObject>> = GameOrder.records(apps).map { it.author to it.m }

/**
 * A board game on a grid (tic-tac-toe, Connect Four). The one who starts it plays first (1);
 * the first other person to move takes the other side (2): in a private chat, the other person.
 * A move counts only if it is its player's turn, on a free cell (or a column with room) and
 * the game isn't over. Anything else is ignored, the same on every phone.
 */
data class GridState(
    val type: GameType,
    val cols: Int,
    val rows: Int,
    /** Row-major, 0 empty, 1 the starter, 2 the other side. */
    val cells: List<Int>,
    val players: List<FeedId>,
    val moves: Int,
    val winner: Int = 0,
    /** The winning cells. */
    val line: List<Int> = emptyList(),
    val last: Int = -1,
    /** #124: the player who left, which ends the game with no winner. */
    val leftBy: FeedId? = null,
) {
    val draw: Boolean get() = leftBy == null && winner == 0 && cells.none { it == 0 }
    val over: Boolean get() = winner != 0 || draw || leftBy != null

    /** Whose turn (1 or 2), 0 once over. */
    val turn: Int get() = if (over) 0 else if (moves % 2 == 0) 1 else 2

    /** Who plays [side], if known yet. */
    fun player(side: Int): FeedId? = players.getOrNull(side - 1)

    fun sideOf(feed: FeedId?): Int = when (feed) {
        null -> 0
        players.getOrNull(0) -> 1
        players.getOrNull(1) -> 2
        else -> 0
    }

    /** Can [feed] move now? The second side is open to anyone but the starter until taken. */
    fun canMove(feed: FeedId): Boolean = when (turn) {
        0 -> false
        1 -> feed == players[0]
        else -> players.getOrNull(1)?.let { it == feed } ?: (feed != players[0])
    }

    /**
     * Can [feed] leave: a player, or (while the second side is open) anyone but the starter,
     * which in a private chat is the other person turning the game down.
     */
    fun canLeave(feed: FeedId): Boolean = !over && (sideOf(feed) != 0 || (players.size == 1 && feed != players[0]))

    /** The cell a move at [col] (Connect Four) or [cell] (tic-tac-toe) fills, or -1 if it can't. */
    fun target(at: Int): Int = when (type) {
        GameType.TTT -> if (at in cells.indices && cells[at] == 0) at else -1
        GameType.C4 -> if (at !in 0 until cols) -1 else (rows - 1 downTo 0).map { it * cols + at }.firstOrNull { cells[it] == 0 } ?: -1
        else -> -1
    }

    companion object {
        fun start(type: GameType, creator: FeedId): GridState = when (type) {
            GameType.TTT -> GridState(type, 3, 3, List(9) { 0 }, listOf(creator), 0)
            GameType.C4 -> GridState(type, 7, 6, List(42) { 0 }, listOf(creator), 0)
            else -> error("not a grid game")
        }

        private fun need(type: GameType) = if (type == GameType.TTT) 3 else 4

        /** Plays [moves] ({"at": cell or column}) from [creator]'s start, in the order given. */
        fun play(type: GameType, creator: FeedId, moves: List<Pair<FeedId, JSONObject>>): GridState =
            play(type, creator, moves.mapIndexed { i, (a, m) -> GameRec(a, i.toLong(), i.toLong(), m) })

        /** fix091: plays a card's records ([GameOrder.records]); a move waits for the ply it was made at. */
        @JvmName("playRecords")
        fun play(type: GameType, creator: FeedId, recs: List<GameRec>): GridState =
            GameOrder.fold(recs, start(type, creator), { it.moves }, { it.m.has("at") }, { s, r -> s.canMove(r.author) }) { s, r -> s.step(r.author, r.m) }
    }

    /** One record: a leave, or a move if it's its author's turn on a free cell (anything else changes nothing). */
    private fun step(author: FeedId, m: JSONObject): GridState {
        if (GameRecords.isLeave(m)) return if (canLeave(author)) copy(leftBy = author) else this
        if (!m.has("at")) return this
        if (!canMove(author)) return this
        val cell = target(m.optInt("at", -1))
        return if (cell < 0) this else apply(author, cell)
    }

    /** [author] plays [cell] (already checked). */
    fun apply(author: FeedId, cell: Int): GridState {
        val side = turn
        val cs = cells.toMutableList().also { it[cell] = side }
        val ps = if (side == 2 && players.size == 1) players + author else players
        val line = winLine(cs, cell)
        return copy(cells = cs, players = ps, moves = moves + 1, winner = if (line.isNotEmpty()) side else 0, line = line, last = cell)
    }

    private fun winLine(cs: List<Int>, cell: Int): List<Int> {
        val side = cs[cell]
        val r0 = cell / cols
        val c0 = cell % cols
        val n = need(type)
        for ((dr, dc) in listOf(0 to 1, 1 to 0, 1 to 1, 1 to -1)) {
            val run = ArrayList<Int>()
            run += cell
            for (sign in listOf(1, -1)) {
                var r = r0 + dr * sign
                var c = c0 + dc * sign
                while (r in 0 until rows && c in 0 until cols && cs[r * cols + c] == side) {
                    run += r * cols + c
                    r += dr * sign
                    c += dc * sign
                }
            }
            if (run.size >= n) return run.sorted()
        }
        return emptyList()
    }
}

/** One finished game for the pair's score: who won (null: a draw) and when it ended. */
data class GameResult(val winner: FeedId?, val at: Long)

/** chat lane (#104): the score and streak between two people. */
object GameStats {
    data class Score(val mine: Int, val theirs: Int, val draws: Int, val streakDays: Int)

    /**
     * [results] of finished games between me and them. The streak counts the days in a row,
     * ending today or yesterday, on which they finished a game.
     */
    fun score(results: List<GameResult>, me: FeedId, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Score {
        val mine = results.count { it.winner == me }
        val draws = results.count { it.winner == null }
        val theirs = results.size - mine - draws
        val days = results.map { java.time.Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }.toSet()
        var d = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        if (d !in days) d = d.minusDays(1)
        var streak = 0
        while (d in days) {
            streak++
            d = d.minusDays(1)
        }
        return Score(mine, theirs, draws, streak)
    }
}
