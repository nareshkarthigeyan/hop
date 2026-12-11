package social.hop.data

import social.hop.data.model.FeedId

/**
 * chat lane (#104): chess rules, written for Hop and proven against the standard perft positions
 * (see ChessTest). Squares are 0..63, a1 = 0, h1 = 7, a8 = 56. Pieces are signed: white
 * positive, black negative; 1 pawn, 2 knight, 3 bishop, 4 rook, 5 queen, 6 king.
 */
object Chess {
    const val PAWN = 1
    const val KNIGHT = 2
    const val BISHOP = 3
    const val ROOK = 4
    const val QUEEN = 5
    const val KING = 6

    const val START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

    private val KNIGHT_STEPS = arrayOf(intArrayOf(1, 2), intArrayOf(2, 1), intArrayOf(2, -1), intArrayOf(1, -2), intArrayOf(-1, -2), intArrayOf(-2, -1), intArrayOf(-2, 1), intArrayOf(-1, 2))
    private val KING_STEPS = arrayOf(intArrayOf(1, 0), intArrayOf(1, 1), intArrayOf(0, 1), intArrayOf(-1, 1), intArrayOf(-1, 0), intArrayOf(-1, -1), intArrayOf(0, -1), intArrayOf(1, -1))
    private val ROOK_DIRS = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))
    private val BISHOP_DIRS = arrayOf(intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1))

    fun file(sq: Int) = sq and 7
    fun rank(sq: Int) = sq shr 3
    fun sq(file: Int, rank: Int) = rank * 8 + file
    fun name(sq: Int) = "${'a' + file(sq)}${rank(sq) + 1}"
    fun parseSquare(s: String): Int {
        if (s.length != 2) return -1
        val f = s[0] - 'a'
        val r = s[1] - '1'
        return if (f in 0..7 && r in 0..7) sq(f, r) else -1
    }

    private const val CASTLE_WK = 1
    private const val CASTLE_WQ = 2
    private const val CASTLE_BK = 4
    private const val CASTLE_BQ = 8

    /** A move: from, to, and the piece type a pawn becomes (0 if none). */
    data class Move(val from: Int, val to: Int, val promo: Int = 0) {
        /** Long algebraic, like e2e4 or e7e8q. */
        val uci: String get() = name(from) + name(to) + (if (promo == 0) "" else "nbrq"[promo - 2].toString())

        companion object {
            fun parse(s: String): Move? {
                if (s.length !in 4..5) return null
                val f = parseSquare(s.substring(0, 2))
                val t = parseSquare(s.substring(2, 4))
                if (f < 0 || t < 0) return null
                val p = if (s.length == 5) "nbrq".indexOf(s[4]).takeIf { it >= 0 }?.plus(2) ?: return null else 0
                return Move(f, t, p)
            }
        }
    }

    /** A position. Immutable; [play] returns the next one. */
    class Position(
        val board: IntArray,
        /** 1 white to move, -1 black. */
        val side: Int,
        val castling: Int,
        /** The square a pawn could be taken en passant on, or -1. */
        val ep: Int,
        val halfmove: Int,
        val fullmove: Int,
    ) {
        fun at(sq: Int) = board[sq]

        fun king(color: Int): Int {
            for (i in 0 until 64) if (board[i] == KING * color) return i
            return -1
        }

        /** Is [sq] attacked by [by] (1 white, -1 black)? */
        fun attacked(sq: Int, by: Int): Boolean {
            val f = file(sq)
            val r = rank(sq)
            // Pawns: a white pawn attacks from one rank below.
            val pr = r - by
            if (pr in 0..7) {
                for (df in intArrayOf(-1, 1)) {
                    val pf = f + df
                    if (pf in 0..7 && board[sq(pf, pr)] == PAWN * by) return true
                }
            }
            for (st in KNIGHT_STEPS) {
                val nf = f + st[0]
                val nr = r + st[1]
                if (nf in 0..7 && nr in 0..7 && board[sq(nf, nr)] == KNIGHT * by) return true
            }
            for (st in KING_STEPS) {
                val nf = f + st[0]
                val nr = r + st[1]
                if (nf in 0..7 && nr in 0..7 && board[sq(nf, nr)] == KING * by) return true
            }
            for (d in ROOK_DIRS) if (slides(f, r, d, by, ROOK)) return true
            for (d in BISHOP_DIRS) if (slides(f, r, d, by, BISHOP)) return true
            return false
        }

        private fun slides(f0: Int, r0: Int, d: IntArray, by: Int, kind: Int): Boolean {
            var f = f0 + d[0]
            var r = r0 + d[1]
            while (f in 0..7 && r in 0..7) {
                val p = board[sq(f, r)]
                if (p != 0) return p == kind * by || p == QUEEN * by
                f += d[0]
                r += d[1]
            }
            return false
        }

        fun inCheck(color: Int = side): Boolean {
            val k = king(color)
            return k >= 0 && attacked(k, -color)
        }

        /** Moves that follow the piece rules, before checking whether they leave the king in check. */
        private fun pseudo(): List<Move> {
            val out = ArrayList<Move>(48)
            val me = side
            for (from in 0 until 64) {
                val p = board[from]
                if (p == 0 || (p > 0) != (me > 0)) continue
                val f = file(from)
                val r = rank(from)
                when (p * me) {
                    PAWN -> {
                        val dir = me
                        val last = if (me > 0) 7 else 0
                        val home = if (me > 0) 1 else 6
                        fun add(to: Int) {
                            if (rank(to) == last) for (k in QUEEN downTo KNIGHT) out += Move(from, to, k) else out += Move(from, to)
                        }
                        val one = sq(f, r + dir)
                        if (board[one] == 0) {
                            add(one)
                            if (r == home) {
                                val two = sq(f, r + 2 * dir)
                                if (board[two] == 0) out += Move(from, two)
                            }
                        }
                        for (df in intArrayOf(-1, 1)) {
                            val tf = f + df
                            if (tf !in 0..7) continue
                            val to = sq(tf, r + dir)
                            val t = board[to]
                            if (t != 0 && (t > 0) != (me > 0)) add(to) else if (to == ep) out += Move(from, to)
                        }
                    }
                    KNIGHT, KING -> {
                        for (st in if (p * me == KNIGHT) KNIGHT_STEPS else KING_STEPS) {
                            val nf = f + st[0]
                            val nr = r + st[1]
                            if (nf !in 0..7 || nr !in 0..7) continue
                            val to = sq(nf, nr)
                            val t = board[to]
                            if (t == 0 || (t > 0) != (me > 0)) out += Move(from, to)
                        }
                        if (p * me == KING) castles(from, out)
                    }
                    else -> {
                        val dirs = when (p * me) {
                            BISHOP -> BISHOP_DIRS
                            ROOK -> ROOK_DIRS
                            else -> BISHOP_DIRS + ROOK_DIRS
                        }
                        for (d in dirs) {
                            var nf = f + d[0]
                            var nr = r + d[1]
                            while (nf in 0..7 && nr in 0..7) {
                                val to = sq(nf, nr)
                                val t = board[to]
                                if (t == 0) {
                                    out += Move(from, to)
                                } else {
                                    if ((t > 0) != (me > 0)) out += Move(from, to)
                                    break
                                }
                                nf += d[0]
                                nr += d[1]
                            }
                        }
                    }
                }
            }
            return out
        }

        private fun castles(from: Int, out: MutableList<Move>) {
            val me = side
            val home = if (me > 0) 4 else 60
            if (from != home || attacked(home, -me)) return
            val (k, q) = if (me > 0) CASTLE_WK to CASTLE_WQ else CASTLE_BK to CASTLE_BQ
            if (castling and k != 0 && board[home + 1] == 0 && board[home + 2] == 0 && board[home + 3] == ROOK * me &&
                !attacked(home + 1, -me) && !attacked(home + 2, -me)
            ) {
                out += Move(home, home + 2)
            }
            if (castling and q != 0 && board[home - 1] == 0 && board[home - 2] == 0 && board[home - 3] == 0 && board[home - 4] == ROOK * me &&
                !attacked(home - 1, -me) && !attacked(home - 2, -me)
            ) {
                out += Move(home, home - 2)
            }
        }

        /** Every legal move. */
        fun legal(): List<Move> = pseudo().filter { m -> !play(m).inCheck(side) }

        fun legalFrom(sq: Int): List<Move> = legal().filter { it.from == sq }

        /** The move [m] if it is legal here (a promotion needs its piece). */
        fun find(m: Move): Move? = legal().firstOrNull { it == m }

        /** Plays [m] (assumed at least pseudo-legal). */
        fun play(m: Move): Position {
            val b = board.copyOf()
            val p = b[m.from]
            val me = side
            val captured = b[m.to]
            var ep2 = -1
            var cast = castling
            b[m.to] = if (m.promo != 0) m.promo * me else p
            b[m.from] = 0
            if (p * me == PAWN) {
                if (m.to == ep) b[m.to - 8 * me] = 0
                if (kotlin.math.abs(m.to - m.from) == 16) ep2 = (m.from + m.to) / 2
            }
            if (p * me == KING) {
                if (m.to - m.from == 2) { b[m.from + 1] = b[m.from + 3]; b[m.from + 3] = 0 }
                if (m.from - m.to == 2) { b[m.from - 1] = b[m.from - 4]; b[m.from - 4] = 0 }
                cast = cast and (if (me > 0) (CASTLE_WK or CASTLE_WQ) else (CASTLE_BK or CASTLE_BQ)).inv()
            }
            for (s in intArrayOf(m.from, m.to)) {
                when (s) {
                    0 -> cast = cast and CASTLE_WQ.inv()
                    7 -> cast = cast and CASTLE_WK.inv()
                    56 -> cast = cast and CASTLE_BQ.inv()
                    63 -> cast = cast and CASTLE_BK.inv()
                }
            }
            val reset = p * me == PAWN || captured != 0
            return Position(b, -me, cast, ep2, if (reset) 0 else halfmove + 1, fullmove + (if (me < 0) 1 else 0))
        }

        /** Was [m] a capture (en passant included)? */
        fun isCapture(m: Move) = board[m.to] != 0 || (board[m.from] * side == PAWN && m.to == ep)

        /** Board, side, castling and a takeable en passant square: what repetition compares. */
        fun key(): String {
            val epReal = if (ep >= 0 && legal().any { it.to == ep && board[it.from] * side == PAWN }) ep else -1
            return board.joinToString(",") + "|" + side + "|" + castling + "|" + epReal
        }

        /** Too little left for either side to mate: K v K, K and one minor v K, or bishops all on one colour. */
        fun insufficient(): Boolean {
            val rest = ArrayList<Pair<Int, Int>>()
            for (i in 0 until 64) {
                val t = kotlin.math.abs(board[i])
                if (t == 0 || t == KING) continue
                if (t == PAWN || t == ROOK || t == QUEEN) return false
                rest += t to i
            }
            if (rest.size <= 1) return true
            if (rest.all { it.first == BISHOP }) return rest.map { (file(it.second) + rank(it.second)) % 2 }.toSet().size == 1
            return false
        }

        /** Standard algebraic notation for legal move [m], with + or #. */
        fun san(m: Move): String {
            val p = board[m.from] * side
            val s = StringBuilder()
            if (p == KING && kotlin.math.abs(m.to - m.from) == 2) {
                s.append(if (m.to > m.from) "O-O" else "O-O-O")
            } else {
                val cap = isCapture(m)
                if (p == PAWN) {
                    if (cap) s.append('a' + file(m.from)).append('x')
                    s.append(name(m.to))
                    if (m.promo != 0) s.append('=').append(" NBRQ"[m.promo - 1])
                } else {
                    s.append(" PNBRQK"[p])
                    val others = legal().filter { it.to == m.to && it.from != m.from && board[it.from] == board[m.from] }
                    if (others.isNotEmpty()) {
                        when {
                            others.none { file(it.from) == file(m.from) } -> s.append('a' + file(m.from))
                            others.none { rank(it.from) == rank(m.from) } -> s.append(rank(m.from) + 1)
                            else -> s.append(name(m.from))
                        }
                    }
                    if (cap) s.append('x')
                    s.append(name(m.to))
                }
            }
            val next = play(m)
            if (next.inCheck()) s.append(if (next.legal().isEmpty()) "#" else "+")
            return s.toString()
        }

        fun fen(): String {
            val sb = StringBuilder()
            for (r in 7 downTo 0) {
                var empty = 0
                for (f in 0..7) {
                    val p = board[sq(f, r)]
                    if (p == 0) { empty++; continue }
                    if (empty > 0) { sb.append(empty); empty = 0 }
                    val c = " pnbrqk"[kotlin.math.abs(p)]
                    sb.append(if (p > 0) c.uppercaseChar() else c)
                }
                if (empty > 0) sb.append(empty)
                if (r > 0) sb.append('/')
            }
            val cs = buildString {
                if (castling and CASTLE_WK != 0) append('K')
                if (castling and CASTLE_WQ != 0) append('Q')
                if (castling and CASTLE_BK != 0) append('k')
                if (castling and CASTLE_BQ != 0) append('q')
            }.ifEmpty { "-" }
            return "$sb ${if (side > 0) "w" else "b"} $cs ${if (ep < 0) "-" else name(ep)} $halfmove $fullmove"
        }

        companion object {
            fun fromFen(fen: String): Position {
                val parts = fen.trim().split(Regex("\\s+"))
                val b = IntArray(64)
                var r = 7
                var f = 0
                for (ch in parts[0]) {
                    when {
                        ch == '/' -> { r--; f = 0 }
                        ch.isDigit() -> f += ch - '0'
                        else -> {
                            val t = " pnbrqk".indexOf(ch.lowercaseChar())
                            require(t > 0) { "bad FEN" }
                            b[sq(f, r)] = if (ch.isUpperCase()) t else -t
                            f++
                        }
                    }
                }
                val side = if (parts.getOrNull(1) == "b") -1 else 1
                var cast = 0
                parts.getOrNull(2)?.forEach {
                    when (it) {
                        'K' -> cast = cast or CASTLE_WK
                        'Q' -> cast = cast or CASTLE_WQ
                        'k' -> cast = cast or CASTLE_BK
                        'q' -> cast = cast or CASTLE_BQ
                    }
                }
                val ep = parts.getOrNull(3)?.let { parseSquare(it) } ?: -1
                return Position(b, side, cast, ep, parts.getOrNull(4)?.toIntOrNull() ?: 0, parts.getOrNull(5)?.toIntOrNull() ?: 1)
            }

            fun start() = fromFen(START)
        }
    }

    /** Leaf count to [depth]: the standard check that a move generator is right. */
    fun perft(p: Position, depth: Int): Long {
        if (depth == 0) return 1
        val moves = p.legal()
        if (depth == 1) return moves.size.toLong()
        var n = 0L
        for (m in moves) n += perft(p.play(m), depth - 1)
        return n
    }
}

/**
 * chat lane (#104): a chess game from its records. The card says whether its creator plays
 * white and the time per move (0: none). Moves are {"m": "e2e4", "ply": n}: one counts only if
 * its author plays the side to move, it is legal, and it is the next ply. The other side goes to
 * the first other person to move for it. Either player can resign, or offer a draw the other
 * accepts. The game ends on mate, stalemate, threefold repetition, the 50-move rule, too little
 * material, or (with a time control) a move that came too late.
 */
data class ChessGame(
    val position: Chess.Position,
    val white: FeedId?,
    val black: FeedId?,
    val sans: List<String>,
    val ucis: List<String>,
    val last: Chess.Move?,
    val end: End?,
    /** The player offering a draw right now, if any. */
    val drawOffer: FeedId?,
    /** When the last move was made (for the clock). */
    val lastAt: Long,
    val perMove: Long,
    val creatorWhite: Boolean,
) {
    enum class Reason(val text: String) {
        MATE("checkmate"), STALEMATE("stalemate"), REPETITION("threefold repetition"), FIFTY("the 50-move rule"),
        MATERIAL("not enough pieces to mate"), RESIGN("resignation"), AGREED("agreement"), TIME("time"),
        /** #124: the other person left while their seat was still open. */
        LEFT("leaving"),
    }

    /** How it ended: the winner (null for a draw) and why. */
    data class End(val winner: FeedId?, val winnerColor: Int, val reason: Reason, val by: FeedId? = null) {
        /** Ended by someone leaving with nobody to win it: a resignation before the other seat was taken, or [Reason.LEFT]. */
        val abandoned: Boolean get() = reason == Reason.LEFT || (reason == Reason.RESIGN && winner == null)
    }

    val over: Boolean get() = end != null

    fun colorOf(feed: FeedId?): Int = when {
        feed == null -> 0
        feed == white -> 1
        feed == black -> -1
        else -> 0
    }

    fun playerOf(color: Int): FeedId? = if (color > 0) white else black

    /** Can [feed] move now: it's their colour's turn, or that colour is still open and they aren't playing the other. */
    fun canMove(feed: FeedId): Boolean {
        if (over) return false
        val p = playerOf(position.side)
        return if (p != null) p == feed else playerOf(-position.side) != feed
    }

    /** Pieces taken from [color] (types), and material balance for white (pawn 1, minor 3, rook 5, queen 9). */
    fun captured(color: Int): List<Int> {
        val start = mapOf(Chess.PAWN to 8, Chess.KNIGHT to 2, Chess.BISHOP to 2, Chess.ROOK to 2, Chess.QUEEN to 1)
        val now = position.board.filter { it != 0 && (it > 0) == (color > 0) }.groupingBy { kotlin.math.abs(it) }.eachCount()
        // Promoted pieces count against the pawns they came from.
        val out = ArrayList<Int>()
        var extra = 0
        for (t in listOf(Chess.QUEEN, Chess.ROOK, Chess.BISHOP, Chess.KNIGHT)) {
            val gone = start.getValue(t) - (now[t] ?: 0)
            if (gone > 0) repeat(gone) { out += t } else extra += -gone
        }
        val pawnsGone = 8 - (now[Chess.PAWN] ?: 0) - extra
        repeat(pawnsGone.coerceAtLeast(0)) { out += Chess.PAWN }
        return out.sortedDescending()
    }

    fun material(): Int {
        val v = intArrayOf(0, 1, 3, 3, 5, 9, 0)
        return position.board.sumOf { if (it > 0) v[it] else -v[-it] }
    }

    /** The moves as PGN. */
    fun pgn(whiteName: String, blackName: String, date: java.time.LocalDate): String {
        val result = when {
            end == null -> "*"
            end.winnerColor > 0 -> "1-0"
            end.winnerColor < 0 -> "0-1"
            else -> "1/2-1/2"
        }
        val head = listOf(
            "Event" to "Hop chat game", "Site" to "Hop", "Date" to date.toString().replace('-', '.'),
            "White" to whiteName, "Black" to blackName, "Result" to result,
        ).joinToString("\n") { (k, v) -> "[$k \"${v.replace("\"", "'")}\"]" }
        val body = sans.chunked(2).mapIndexed { i, pair -> "${i + 1}. " + pair.joinToString(" ") }.joinToString(" ")
        return "$head\n\n${if (body.isEmpty()) result else "$body $result"}"
    }

    companion object {
        const val DAY = 24L * 60 * 60 * 1000

        fun card(creatorWhite: Boolean, perMove: Long): org.json.JSONObject =
            org.json.JSONObject().put("g", GameType.CHESS.id).put("cw", creatorWhite).put("tc", perMove)

        /** Plays [moves] (author, data, ts) in the order given. */
        fun play(creator: FeedId, creatorWhite: Boolean, perMove: Long, startAt: Long, moves: List<Triple<FeedId, org.json.JSONObject, Long>>): ChessGame =
            play(creator, creatorWhite, perMove, startAt, moves.mapIndexed { i, (a, m, ts) -> GameRec(a, i.toLong(), ts, m) })

        /** fix091: plays a card's records ([GameOrder.records]); a move waits for its ply. */
        @JvmName("playRecords")
        fun play(creator: FeedId, creatorWhite: Boolean, perMove: Long, startAt: Long, recs: List<GameRec>): ChessGame {
            val g = ChessGame(
                Chess.Position.start(), if (creatorWhite) creator else null, if (creatorWhite) null else creator,
                emptyList(), emptyList(), null, null, null, startAt, perMove.coerceAtLeast(0), creatorWhite,
            )
            val seen = HashMap<String, Int>()
            seen[g.position.key()] = 1
            return GameOrder.fold(recs, g, { it.ucis.size }, { it.m.has("m") }, { s, r -> s.canMove(r.author) }) { s, r -> s.step(r.author, r.m, r.ts, seen) }
        }
    }

    /** One record, checked ([seen]: positions so far, for repetition). */
    private fun step(author: FeedId, m: org.json.JSONObject, ts: Long, seen: HashMap<String, Int>): ChessGame {
        var g = this
        if (g.over) return g
        val mine = g.colorOf(author)
        when {
            m.optBoolean("resign") || (GameRecords.isLeave(m) && mine != 0) -> if (mine != 0) {
                g = g.copy(end = End(g.playerOf(-mine), -mine, Reason.RESIGN, by = author), drawOffer = null)
            }
            // #124: someone not seated leaves while a seat is open (a private chat's other person).
            GameRecords.isLeave(m) -> if ((g.white == null || g.black == null) && author != g.white && author != g.black) {
                g = g.copy(end = End(null, 0, Reason.LEFT, by = author), drawOffer = null)
            }
            m.optString("claim") == "time" -> if (mine != 0 && mine != g.position.side && g.flagged(ts)) {
                g = g.copy(end = End(author, mine, Reason.TIME), drawOffer = null)
            }
            m.optString("draw") == "offer" -> if (mine != 0 && g.drawOffer == null) g = g.copy(drawOffer = author)
            m.optString("draw") == "accept" -> if (mine != 0 && g.drawOffer != null && g.drawOffer != author) {
                g = g.copy(end = End(null, 0, Reason.AGREED), drawOffer = null)
            }
            m.optString("draw") == "decline" -> if (mine != 0 && g.drawOffer != null && g.drawOffer != author) g = g.copy(drawOffer = null)
            m.has("m") -> {
                if (!g.canMove(author) || m.optInt("ply", -1) != g.ucis.size) return g
                val mv = Chess.Move.parse(m.optString("m")) ?: return g
                val legal = g.position.find(mv) ?: return g
                val color = g.position.side
                // Too slow: the clock ran out before this move.
                if (g.perMove > 0 && g.ucis.isNotEmpty() && ts - g.lastAt > g.perMove) {
                    return g.copy(end = End(g.playerOf(-color), -color, Reason.TIME))
                }
                val san = g.position.san(legal)
                val next = g.position.play(legal)
                val key = next.key()
                val count = (seen[key] ?: 0) + 1
                seen[key] = count
                g = g.copy(
                    position = next,
                    white = if (color > 0 && g.white == null) author else g.white,
                    black = if (color < 0 && g.black == null) author else g.black,
                    sans = g.sans + san,
                    ucis = g.ucis + legal.uci,
                    last = legal,
                    // A move answers a draw offer by declining it.
                    drawOffer = if (g.drawOffer != null && g.drawOffer != author) null else g.drawOffer,
                    lastAt = ts,
                )
                val noMoves = next.legal().isEmpty()
                val end = when {
                    noMoves && next.inCheck() -> End(g.playerOf(color), color, Reason.MATE)
                    noMoves -> End(null, 0, Reason.STALEMATE)
                    count >= 3 -> End(null, 0, Reason.REPETITION)
                    next.halfmove >= 100 -> End(null, 0, Reason.FIFTY)
                    next.insufficient() -> End(null, 0, Reason.MATERIAL)
                    else -> null
                }
                if (end != null) g = g.copy(end = end, drawOffer = null)
            }
        }
        return g
    }

    /** With a time control: has the side to move run out of time by [now] (shown, and settled by the next move)? */
    fun flagged(now: Long): Boolean = !over && perMove > 0 && ucis.isNotEmpty() && now - lastAt > perMove
}
