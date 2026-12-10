package social.hop.ui.messages

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import org.json.JSONObject
import social.hop.data.Chess
import social.hop.data.ChessGame
import social.hop.data.model.ChatItem
import social.hop.data.model.FeedId
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.LocalNow
import social.hop.ui.components.PlayfulButton
import social.hop.ui.components.PlayfulTone
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics
import kotlin.math.roundToInt

/** chat lane (#104): chess pieces as glyphs, the same filled shape for both colours. */
private const val GLYPHS = " ♟♞♝♜♛♚"
private val PIECE_NAMES = listOf("", "pawn", "knight", "bishop", "rook", "queen", "king")

@Composable
private fun boardColors(): Pair<Color, Color> {
    val c = HopTheme.colors
    // A crisp two-tone board in Hop's colours: paper and a soft warm persimmon.
    return if (c.isDark) Color(0xFF2B2725) to Color(0xFF5A3A2E) else Color(0xFFFFFAF3) to Color(0xFFF6C3AC)
}

private val PAPER = Color(0xFFFFFDF8)
private val INK = Color(0xFF1A1513)

/** A piece: solid paper-white with an ink outline, or solid ink. */
@Composable
private fun PieceGlyph(piece: Int, size: Float, modifier: Modifier = Modifier) {
    if (piece == 0) return
    val g = GLYPHS[kotlin.math.abs(piece)].toString()
    val base = HopTheme.type.body.copy(fontSize = (size * 0.78f).sp, lineHeight = (size * 0.9f).sp)
    Box(modifier, contentAlignment = Alignment.Center) {
        // The outline first (a stroke of the filled glyph), then the fill on top.
        Text(g, style = base.copy(color = INK, drawStyle = androidx.compose.ui.graphics.drawscope.Stroke(width = size * 0.09f, join = androidx.compose.ui.graphics.StrokeJoin.Round)))
        Text(g, style = base.copy(color = if (piece > 0) PAPER else INK))
    }
}

/**
 * The board. Tap a piece then a square, or drag it; legal squares show dots (rings on
 * captures). The last move and a king in check are tinted. [flipped] puts black at the bottom.
 */
@Composable
internal fun ChessBoard(
    pos: Chess.Position,
    flipped: Boolean,
    last: Chess.Move?,
    canMove: Boolean,
    onMove: (Chess.Move) -> Unit,
    modifier: Modifier = Modifier,
    small: Boolean = false,
) {
    val c = HopTheme.colors
    val (light, dark) = boardColors()
    val haptics = rememberHaptics()
    val density = LocalDensity.current
    var selected by remember(pos) { mutableIntStateOf(-1) }
    var drag by remember(pos) { mutableStateOf<Pair<Int, Offset>?>(null) }
    var promoting by remember(pos) { mutableStateOf<Pair<Int, Int>?>(null) }
    val legal = remember(pos) { if (canMove) pos.legal() else emptyList() }
    val from = drag?.first ?: selected
    val targets = legal.filter { it.from == from }.map { it.to }.toSet()
    val check = if (pos.inCheck()) pos.king(pos.side) else -1
    fun squareAt(o: Offset, cell: Float): Int {
        val col = (o.x / cell).toInt().coerceIn(0, 7)
        val row = (o.y / cell).toInt().coerceIn(0, 7)
        return if (flipped) Chess.sq(7 - col, row) else Chess.sq(col, 7 - row)
    }
    fun attempt(f: Int, t: Int) {
        val ms = legal.filter { it.from == f && it.to == t }
        when {
            ms.isEmpty() -> haptics.reject()
            ms.size > 1 -> promoting = f to t
            else -> { haptics.tick(); onMove(ms[0]) }
        }
        selected = -1
    }
    BoxWithConstraints(modifier.aspectRatio(1f).clip(RoundedCornerShape(if (small) 8.dp else 14.dp)).testTag(if (small) "chess-mini" else "chess-board")) {
        val cellPx = with(density) { maxWidth.toPx() } / 8f
        val cellDp = maxWidth / 8
        Column(
            Modifier.fillMaxSize().then(
                if (!canMove) {
                    Modifier
                } else {
                    Modifier
                        .pointerInput(pos) {
                            detectTapGestures { o ->
                                val s = squareAt(o, cellPx)
                                val p = pos.at(s)
                                val live = legal.filter { it.from == selected }.map { it.to }
                                when {
                                    selected >= 0 && s in live -> attempt(selected, s)
                                    p != 0 && (p > 0) == (pos.side > 0) -> { haptics.select(); selected = if (selected == s) -1 else s }
                                    else -> selected = -1
                                }
                            }
                        }
                        .pointerInput(pos) {
                            detectDragGestures(
                                onDragStart = { o ->
                                    val s = squareAt(o, cellPx)
                                    val p = pos.at(s)
                                    if (p != 0 && (p > 0) == (pos.side > 0)) { haptics.select(); drag = s to o; selected = -1 }
                                },
                                onDrag = { ch, d -> drag?.let { (s, o) -> drag = s to (o + d); ch.consume() } },
                                onDragEnd = { drag?.let { (s, o) -> drag = null; val t = squareAt(o, cellPx); if (t != s) attempt(s, t) } },
                                onDragCancel = { drag = null },
                            )
                        }
                },
            ),
        ) {
            for (row in 0 until 8) {
                Row(Modifier.weight(1f)) {
                    for (col in 0 until 8) {
                        val s = if (flipped) Chess.sq(7 - col, row) else Chess.sq(col, 7 - row)
                        val isLight = (Chess.file(s) + Chess.rank(s)) % 2 == 1
                        val base = if (isLight) light else dark
                        val tint = when {
                            s == check -> c.danger.copy(alpha = 0.55f)
                            s == from -> c.accent.copy(alpha = 0.45f)
                            last != null && (s == last.from || s == last.to) -> Color(0xFFF2C94C).copy(alpha = 0.45f)
                            else -> Color.Transparent
                        }
                        Box(
                            Modifier.weight(1f).fillMaxSize().background(base).background(tint)
                                .semantics { contentDescription = Chess.name(s) + (pos.at(s).let { p -> if (p == 0) "" else ", " + (if (p > 0) "white " else "black ") + PIECE_NAMES[kotlin.math.abs(p)] }) }
                                .testTag("sq-${Chess.name(s)}"),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (drag?.first != s) Landing(pos.at(s), cellPx / density.density, fresh = last?.to == s && !small)
                            if (s in targets) {
                                if (pos.at(s) != 0) {
                                    Box(Modifier.fillMaxSize().padding(2.dp).clip(CircleShape).background(Color.Transparent).then(Modifier.ring(c.text.copy(alpha = 0.35f))))
                                } else {
                                    Box(Modifier.size(cellDp * 0.3f).clip(CircleShape).background(c.text.copy(alpha = 0.28f)))
                                }
                            }
                            if (!small) {
                                if ((if (flipped) row == 7 else row == 7)) {
                                    Text("${'a' + Chess.file(s)}", Modifier.align(Alignment.BottomEnd).padding(2.dp), fontSize = 9.sp, color = if (isLight) dark else light, fontWeight = FontWeight.Bold)
                                }
                                if (col == 0) {
                                    Text("${Chess.rank(s) + 1}", Modifier.align(Alignment.TopStart).padding(2.dp), fontSize = 9.sp, color = if (isLight) dark else light, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
        drag?.let { (s, o) ->
            PieceGlyph(
                pos.at(s),
                cellPx / density.density * 1.25f,
                Modifier.offset { IntOffset((o.x - cellPx * 0.62f).roundToInt(), (o.y - cellPx * 1.1f).roundToInt()) },
            )
        }
    }
    promoting?.let { (f, t) ->
        Dialog(onDismissRequest = { promoting = null }) {
            Column(Modifier.background(c.surface, RoundedCornerShape(24.dp)).padding(Space.l), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Promote to", style = HopTheme.type.headline, color = c.text)
                Spacer(Modifier.height(Space.m))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (k in listOf(Chess.QUEEN, Chess.ROOK, Chess.BISHOP, Chess.KNIGHT)) {
                        Box(
                            Modifier.size(60.dp).clip(RoundedCornerShape(16.dp)).background(c.raised)
                                .clickable { promoting = null; haptics.tick(); onMove(Chess.Move(f, t, k)) }
                                .semantics { contentDescription = PIECE_NAMES[k] }
                                .testTag("promote-$k"),
                            contentAlignment = Alignment.Center,
                        ) { PieceGlyph(k * pos.side, 48f) }
                    }
                }
            }
        }
    }
}

private fun Modifier.ring(color: Color) = this.border(4.dp, color, CircleShape)

/** A piece that lands with a little bounce when it just moved there. */
@Composable
private fun Landing(piece: Int, cell: Float, fresh: Boolean) {
    if (piece == 0) return
    val reduced = HopTheme.reducedMotion
    val s = remember(piece) { Animatable(if (fresh && !reduced) 0.7f else 1f) }
    LaunchedEffect(piece) { s.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium)) }
    PieceGlyph(piece, cell, Modifier.graphicsLayer { scaleX = s.value; scaleY = s.value })
}

/** A player's row: who, a "Your turn" chip when it's theirs, the pieces they took and their lead. */
@Composable
private fun Captured(game: ChessGame, color: Int, name: String, toMove: Boolean) {
    val c = HopTheme.colors
    val lead = game.material() * color
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (toMove) c.accentSoft else Color.Transparent)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(14.dp).clip(CircleShape).background(if (color > 0) PAPER else INK).border(1.5.dp, INK, CircleShape))
        Spacer(Modifier.width(10.dp))
        Text(name, style = HopTheme.type.body.copy(fontWeight = FontWeight.Bold), color = c.text)
        if (toMove) {
            Spacer(Modifier.width(8.dp))
            Text(
                if (name == "You") "Your turn" else "Thinking…",
                style = HopTheme.type.caption.copy(fontWeight = FontWeight.Bold),
                color = c.onAccent,
                modifier = Modifier.clip(CircleShape).background(c.accent).padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically) {
            game.captured(-color).forEach { t -> PieceGlyph(t * -color, 22f) }
        }
        if (lead > 0) {
            Spacer(Modifier.width(6.dp))
            Text("+$lead", style = HopTheme.type.callout.copy(fontWeight = FontWeight.Bold), color = c.secondary)
        }
    }
}

/** The chess screen's body: players, the board, and draw / resign / PGN. */
@Composable
internal fun ChessPlay(chat: String, item: ChatItem, g: GameView.Chess, me: FeedId?, names: Map<FeedId, String>, onRematch: () -> Unit) {
    val c = HopTheme.colors
    val container = LocalAppContainer.current
    val clipboard = LocalClipboardManager.current
    val haptics = rememberHaptics()
    val move = rememberGameMove(chat, item.id)
    val game = g.game
    val now = LocalNow.current
    // My move shows at once; it's dropped when the records catch up (or replaced if refused).
    var pending by remember(game.ucis.size) { mutableStateOf<Chess.Move?>(null) }
    val shown = pending?.let { game.position.play(it) } ?: game.position
    val myColor = game.colorOf(me).let { if (it == 0 && me != null && game.canMove(me)) game.position.side else it }
    val flipped = myColor < 0
    fun nameOf(color: Int): String {
        val f = game.playerOf(color)
        return when {
            f == null -> "Open seat"
            f == me -> "You"
            else -> names[f] ?: "Someone"
        }
    }
    var confirmResign by remember { mutableStateOf(false) }
    var myName by remember { mutableStateOf("You") }
    LaunchedEffect(Unit) { myName = ChatApps.myName(container) }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        val top = if (flipped) 1 else -1
        Text(g.status(me, names, if (social.hop.data.model.ChatIds.isGroup(chat)) null else chat), style = HopTheme.type.title.copy(fontWeight = FontWeight.Bold), color = c.text, modifier = Modifier.padding(bottom = Space.s).testTag("game-turn"))
        Captured(game, top, nameOf(top), shown.side == top && !game.over)
        ChessBoard(
            shown,
            flipped,
            pending ?: game.last,
            canMove = me != null && pending == null && game.canMove(me) && !game.flagged(now),
            onMove = { m ->
                pending = m
                val next = game.playerOf(-game.position.side)
                move(JSONObject().put("g", "chess").put("m", m.uci).put("ply", game.ucis.size).put("next", next ?: ""))
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Captured(game, -top, nameOf(-top), shown.side == -top && !game.over)
        if (game.perMove > 0 && !game.over && game.ucis.isNotEmpty()) {
            val left = game.perMove - (now - game.lastAt)
            Text(
                if (left > 0) "${hoursLeft(left)} left for this move" else "Out of time",
                style = HopTheme.type.caption,
                color = if (left in 1..3_600_000) c.danger else c.secondary,
            )
        }
        Spacer(Modifier.height(Space.m))
        val mine = myColor != 0 && game.colorOf(me) != 0
        if (!game.over && pending == null && (me == null || !game.canMove(me))) {
            WaitingFor(chat, social.hop.data.GameType.CHESS, game.playerOf(game.position.side), me, names, Modifier.padding(bottom = Space.m))
        }
        when {
            game.over -> PlayfulButton("Rematch", onRematch, Modifier.testTag("game-rematch"), leading = "🔁")
            game.drawOffer != null && game.drawOffer != me && mine -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PlayfulButton("Accept draw", { move(JSONObject().put("g", "chess").put("draw", "accept")) }, Modifier.testTag("chess-draw-accept"), small = true)
                PlayfulButton("No thanks", { move(JSONObject().put("g", "chess").put("draw", "decline")) }, Modifier.testTag("chess-draw-decline"), tone = PlayfulTone.Soft, small = true)
            }
            mine -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val claim = game.flagged(now) && game.position.side != game.colorOf(me)
                if (claim) {
                    PlayfulButton("Claim the win", { move(JSONObject().put("g", "chess").put("claim", "time")) }, Modifier.testTag("chess-claim"), small = true)
                }
                PlayfulButton(
                    if (game.drawOffer == me) "Draw offered" else "Offer draw",
                    { haptics.tick(); move(JSONObject().put("g", "chess").put("draw", "offer")) },
                    Modifier.testTag("chess-draw"),
                    tone = PlayfulTone.Soft,
                    small = true,
                    enabled = game.drawOffer == null && game.ucis.size >= 2,
                )
                PlayfulButton("Resign", { confirmResign = true }, Modifier.testTag("chess-resign"), tone = PlayfulTone.Soft, small = true)
            }
        }
        if (game.sans.isNotEmpty()) {
            Spacer(Modifier.height(Space.m))
            Text(
                game.sans.chunked(2).mapIndexed { i, p -> "${i + 1}. ${p.joinToString(" ")}" }.joinToString("  "),
                style = HopTheme.type.caption,
                color = c.secondary,
                modifier = Modifier.fillMaxWidth().testTag("chess-moves"),
            )
            Text(
                "Copy PGN",
                style = HopTheme.type.callout.copy(fontWeight = FontWeight.SemiBold),
                color = c.accentText,
                modifier = Modifier.padding(top = 8.dp).clip(RoundedCornerShape(8.dp)).clickable {
                    clipboard.setText(AnnotatedString(game.pgn(nameOf(1).let { if (it == "You") myName else it }, nameOf(-1).let { if (it == "You") myName else it }, java.time.LocalDate.now())))
                    container.toast("PGN copied")
                }.padding(6.dp).testTag("chess-pgn"),
            )
        }
    }
    if (confirmResign) {
        Dialog(onDismissRequest = { confirmResign = false }) {
            Column(Modifier.background(c.surface, RoundedCornerShape(24.dp)).padding(Space.l), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Resign this game?", style = HopTheme.type.headline, color = c.text)
                Spacer(Modifier.height(Space.m))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PlayfulButton("Keep playing", { confirmResign = false }, tone = PlayfulTone.Soft, small = true)
                    PlayfulButton("Resign", { confirmResign = false; move(JSONObject().put("g", "chess").put("resign", true)) }, Modifier.testTag("chess-resign-yes"), tone = PlayfulTone.Danger, small = true)
                }
            }
        }
    }
}

/** "5h 20m", "40m", "<1m". */
internal fun hoursLeft(ms: Long): String {
    val m = ms / 60_000
    return when {
        m < 1 -> "<1m"
        m < 60 -> "${m}m"
        else -> "${m / 60}h ${m % 60}m"
    }
}

/** '+' → Games → Chess: pick a colour and a clock. */
@Composable
internal fun ChessSetupSheet(onStart: (creatorWhite: Boolean, perMove: Long) -> Unit, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    var side by remember { mutableIntStateOf(0) } // 0 random, 1 white, -1 black
    var daily by remember { mutableStateOf(false) }
    social.hop.ui.components.HopSheet(onDismiss = onDismiss, tag = "chess-setup") {
        Text("Chess", style = HopTheme.type.headline, color = c.text)
        Text("Play move by move, whenever suits you both.", style = HopTheme.type.callout, color = c.secondary)
        Spacer(Modifier.height(Space.m))
        Text("You play", style = HopTheme.type.label, color = c.secondary)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((v, label) in listOf(1 to "♔ White", -1 to "♚ Black", 0 to "🎲 Random")) {
                Choice(label, side == v, "chess-side-$v") { side = v }
            }
        }
        Spacer(Modifier.height(Space.m))
        Text("Time per move", style = HopTheme.type.label, color = c.secondary)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice("No limit", !daily, "chess-tc-none") { daily = false }
            Choice("1 day", daily, "chess-tc-day") { daily = true }
        }
        Spacer(Modifier.height(Space.l))
        PlayfulButton(
            "Start game",
            {
                val white = if (side == 0) java.security.SecureRandom().nextBoolean() else side > 0
                onStart(white, if (daily) ChessGame.DAY else 0)
            },
            Modifier.fillMaxWidth().testTag("chess-start"),
            leading = "♟️",
        )
        Spacer(Modifier.height(Space.s))
    }
}

@Composable
private fun Choice(label: String, on: Boolean, tag: String, onClick: () -> Unit) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    Box(
        Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (on) c.accentSoft else c.raised)
            .border(2.dp, if (on) c.accent else Color.Transparent, RoundedCornerShape(14.dp))
            .clickable { haptics.select(); onClick() }
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag(tag),
    ) { Text(label, style = HopTheme.type.callout.copy(fontWeight = FontWeight.SemiBold), color = c.text) }
}
