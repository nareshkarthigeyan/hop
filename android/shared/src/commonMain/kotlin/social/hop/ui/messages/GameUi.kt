package social.hop.ui.messages

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import social.hop.ui.common.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import org.json.JSONObject
import social.hop.data.GameCard
import social.hop.data.GameResult
import social.hop.data.GameStats
import social.hop.data.GameType
import social.hop.data.GridState
import social.hop.data.HopWords
import social.hop.data.Trivia
import social.hop.data.gameMoves
import social.hop.data.withOutbox
import social.hop.data.model.ChatAppKind
import social.hop.data.model.ChatItem
import social.hop.data.model.ChatSend
import social.hop.data.model.FeedId
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.components.Celebrate
import social.hop.ui.components.CountUp
import social.hop.ui.components.Moment
import social.hop.ui.components.PillButton
import social.hop.ui.components.PlayfulButton
import social.hop.ui.components.PlayfulTone
import social.hop.ui.components.StreakFlame
import social.hop.ui.components.wiggle
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics
import java.time.LocalDate
import java.time.ZoneId

// ---- State ------------------------------------------------------------------------

/** chat lane (#104): a game card worked out from its records, the same on every phone. */
internal sealed interface GameView {
    val card: GameCard

    data class Grid(override val card: GameCard, val s: GridState) : GameView
    /** [answer] is the card's own content set's word for [day], resolved once when it was read. */
    data class Words(override val card: GameCard, val day: LocalDate, val answer: String, val players: Map<FeedId, HopWords.Player>) : GameView
    data class Quiz(override val card: GameCard, val round: List<Trivia.Question>, val players: Map<FeedId, Trivia.Player>) : GameView
    data class Chess(override val card: GameCard, val game: social.hop.data.ChessGame) : GameView
}

/**
 * [also]: records from other cards that count in this one (fix091: Hop Words cards for the same
 * day started twice play as one game).
 */
internal fun ChatItem.game(also: List<social.hop.data.model.ChatApp> = emptyList()): GameView? {
    if (appCard != ChatAppKind.GAME || removed) return null
    val card = GameCard.of(author.feed, apps) ?: return null
    val all = if (also.isEmpty()) apps else apps + also
    val moves = gameMoves(all)
    return when (card.type) {
        GameType.TTT, GameType.C4 -> GameView.Grid(card, GridState.play(card.type, author.feed, social.hop.data.GameOrder.records(apps)))
        // No word means the card's content isn't available: it shows its text, which ends in
        // "Update Hop to play", rather than scoring guesses against another list's word.
        GameType.WORDS -> LocalDate.ofEpochDay(card.day).let { d ->
            HopWords.wordFor(d, card.content)?.let { w -> GameView.Words(card, d, w, HopWords.play(d, card.content, moves)) }
        }
        // No round means the card's content isn't available: it shows its text, which ends in
        // "Update Hop to play", rather than asking five questions of some other set.
        GameType.TRIVIA -> Trivia.round(card.seed, card.content)?.let { r -> GameView.Quiz(card, r, Trivia.play(moves)) }
        GameType.CHESS -> GameView.Chess(card, social.hop.data.ChessGame.play(author.feed, card.creatorWhite, card.perMove, ts, social.hop.data.chessMoves(apps)))
    }
}

/** A finished game's result for the pair score, if it is finished (both played, for words and trivia). */
internal fun GameView.result(at: Long): GameResult? = when (this) {
    // #124: a game someone left doesn't count.
    is GameView.Chess -> game.end?.takeIf { !it.abandoned }?.let { GameResult(it.winner, at) }
    is GameView.Grid -> if (!s.over || s.leftBy != null) null else GameResult(if (s.winner == 0) null else s.player(s.winner), at)
    is GameView.Words -> {
        val done = players.values.filter { it.done }
        if (done.size < 2 || done.size != players.size || done.any { it.left }) {
            null
        } else {
            val best = HopWords.ranking(done)
            val a = best[0]
            val b = best[1]
            val tie = a.solved == b.solved && (!a.solved || a.guesses.size == b.guesses.size)
            GameResult(if (tie) null else a.feed, at)
        }
    }
    is GameView.Quiz -> {
        val done = players.values.filter { it.done }
        if (done.size < 2 || done.size != players.size || done.any { it.left }) {
            null
        } else {
            val scores = done.map { it.feed to it.score(round) }.sortedByDescending { it.second }
            GameResult(if (scores[0].second == scores[1].second) null else scores[0].first, at)
        }
    }
}

/** The line under a game for [me]: "Your move", "Maya won", "You solved it in 3". */
/** [dm]: the other person in a private chat, who takes the open side. */
internal fun GameView.status(me: FeedId?, names: Map<FeedId, String>, dm: FeedId? = null): String {
    fun name(f: FeedId?) = f?.let { names[it] } ?: "someone"
    fun left(f: FeedId?) = if (f != null && f == me) "You left the game" else "${name(f).replaceFirstChar { it.uppercase() }} left the game"
    return when (this) {
        is GameView.Grid -> when {
            s.leftBy != null -> left(s.leftBy)
            s.winner != 0 -> if (s.player(s.winner) == me) "You won 🎉" else "${name(s.player(s.winner)).replaceFirstChar { it.uppercase() }} won"
            s.draw -> "It's a draw"
            me != null && s.canMove(me) -> "Your move"
            s.turn == 2 && s.player(2) == null -> if (dm != null && dm != me) "${name(dm).replaceFirstChar { it.uppercase() }}'s turn" else "Who's up for a game?"
            else -> "${name(s.player(s.turn)).replaceFirstChar { it.uppercase() }}'s turn"
        }
        is GameView.Words -> {
            val mine = players[me]
            when {
                mine?.left == true -> "You left the game"
                mine == null -> "Your turn to guess"
                mine.solved -> "You got it in ${mine.guesses.size}"
                mine.done -> "Out of tries"
                else -> "${HopWords.TRIES - mine.guesses.size} tries left"
            } + if (players.size > (if (mine == null) 0 else 1)) " · ${players.size - (if (mine == null) 0 else 1)} more playing" else ""
        }
        is GameView.Chess -> {
            val e = game.end
            when {
                e != null && e.abandoned -> left(e.by ?: game.playerOf(-e.winnerColor))
                e != null && e.winner == null -> "Draw by ${e.reason.text}"
                e != null -> (if (e.winner == me) "You won" else "${name(e.winner).replaceFirstChar { it.uppercase() }} won") + " by ${e.reason.text}" + (if (e.winner == me) "! 🎉" else "")
                game.drawOffer != null && game.drawOffer != me && game.colorOf(me) != 0 -> "${name(game.drawOffer).replaceFirstChar { it.uppercase() }} offers a draw"
                me != null && game.canMove(me) -> if (game.position.inCheck()) "Check. Your move" else "Your move"
                game.playerOf(game.position.side) == null && dm != null && dm != me -> "${name(dm).replaceFirstChar { it.uppercase() }}'s turn"
                game.playerOf(game.position.side) == null -> "Waiting for someone to play ${if (game.position.side > 0) "white" else "black"}"
                else -> "${name(game.playerOf(game.position.side)).replaceFirstChar { it.uppercase() }}'s turn"
            }
        }
        is GameView.Quiz -> {
            val mine = players[me]
            when {
                mine?.left == true -> "You left the game"
                mine == null -> "Your turn to play"
                mine.done -> "You scored ${mine.score(round)}/${Trivia.ROUND}"
                else -> "Question ${mine.next + 1} of ${Trivia.ROUND}"
            }
        }
    }
}

/**
 * Sends a move. fix091: it goes through the app's [social.hop.data.GameOutbox]: written down at
 * once and sent outside this screen, so closing the game (or the app being killed) can't lose it.
 * The board shows it as sending, then its ticks; a refusal shows on the board with Retry.
 */
@Composable
internal fun rememberGameMove(chat: String, cardId: String): (JSONObject) -> Unit {
    val container = LocalAppContainer.current
    return remember(chat, cardId) {
        { m ->
            container.gameOutbox.send(chat, cardId, m)
            ChatApps.touched(chat)
        }
    }
}

/** fix091: the "ply" a turn game's next record carries (null for Hop Words and trivia). */
internal fun GameView.ply(): Int? = when (this) {
    is GameView.Grid -> s.moves
    is GameView.Chess -> game.ucis.size
    else -> null
}

/** Starts a game of [type] in [chat]. */
internal suspend fun startGame(container: social.hop.AppContainer, chat: String, type: GameType, creatorWhite: Boolean = true, perMove: Long = 0): ChatItem {
    val card = GameCard(
        type,
        day = LocalDate.now(ZoneId.systemDefault()).toEpochDay(),
        seed = java.security.SecureRandom().nextLong(),
        creatorWhite = creatorWhite,
        perMove = perMove,
        content = GameCard.newContent(type),
    )
    return ChatApps.start(container, chat, ChatAppKind.GAME, type.fallback(ChatApps.myName(container)), card.encode())
}

// ---- Picker and card --------------------------------------------------------------

/** '+' → Games. Today's Hop Words opens the chat's existing one, if any. */
@Composable
internal fun GamePickerSheet(onPick: (GameType) -> Unit, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    HopSheet(onDismiss = onDismiss, tag = "game-picker") {
        Text("Play a game", style = HopTheme.type.headline, color = c.text, modifier = Modifier.padding(bottom = Space.s))
        GameType.entries.forEach { t ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onPick(t) }.padding(vertical = 12.dp, horizontal = 4.dp).testTag("game-${t.id}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(44.dp).clip(CircleShape).background(c.raised), contentAlignment = Alignment.Center) { Text(t.emoji, fontSize = 20.sp) }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(t.title, style = HopTheme.type.body.copy(fontWeight = FontWeight.Medium), color = c.text)
                    Text(t.blurb, style = HopTheme.type.caption, color = c.secondary)
                }
            }
        }
        Spacer(Modifier.height(Space.s))
    }
}

/** The game card in the chat: a small live board and whose move it is. Tap to play. */
@Composable
internal fun GameCardView(item: ChatItem, g: GameView, me: FeedId?, names: Map<FeedId, String>, dm: FeedId? = null, delivery: social.hop.data.MoveState? = null, onOpen: () -> Unit) {
    val c = HopTheme.colors
    val yourTurn = when (g) {
        is GameView.Grid -> me != null && g.s.canMove(me)
        is GameView.Words -> g.players[me]?.done != true
        is GameView.Quiz -> g.players[me]?.done != true
        is GameView.Chess -> me != null && g.game.canMove(me)
    }
    Column(
        Modifier
            .widthIn(max = 280.dp)
            .wiggle(yourTurn)
            .clip(RoundedCornerShape(20.dp))
            .background(c.surface)
            .border(1.dp, if (yourTurn) c.accent else c.hairline, RoundedCornerShape(20.dp))
            .clickable(onClick = onOpen)
            .padding(14.dp)
            .testTag("game-card"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(g.card.type.emoji, fontSize = 18.sp)
            Spacer(Modifier.width(8.dp))
            Text(
                if (g is GameView.Words) "Hop Words #${HopWords.number(g.day)}" else g.card.type.title,
                style = HopTheme.type.callout.copy(fontWeight = FontWeight.SemiBold),
                color = c.text,
            )
        }
        Spacer(Modifier.height(10.dp))
        when (g) {
            is GameView.Grid -> GridBoard(g.s, cell = if (g.card.type == GameType.TTT) 30 else 18, onPlay = null)
            is GameView.Words -> WordsMini(g, me, names)
            is GameView.Quiz -> QuizMini(g, names)
            is GameView.Chess -> ChessBoard(g.game.position, g.game.colorOf(me) < 0, g.game.last, canMove = false, onMove = {}, modifier = Modifier.width(200.dp), small = true)
        }
        Spacer(Modifier.height(10.dp))
        Text(g.turnLine(me, names, dm, delivery), style = HopTheme.type.callout, color = if (yourTurn) c.accentText else c.secondary, modifier = Modifier.testTag("game-status"))
        Text(if (yourTurn) "Tap to play" else "Tap to open", style = HopTheme.type.caption, color = c.tertiary)
    }
}

// ---- Grid games -------------------------------------------------------------------

/**
 * The board. Tic-tac-toe draws X and O; Connect Four drops discs that fall into place with a
 * spring. [onPlay] (cell for tic-tac-toe, column for Connect Four) is null when it's not my move.
 */
@Composable
private fun GridBoard(s: GridState, cell: Int, onPlay: ((Int) -> Unit)?, pending: Int = -1) {
    val c = HopTheme.colors
    val ttt = s.type == GameType.TTT
    Column(
        Modifier
            .clip(RoundedCornerShape(if (ttt) 12.dp else 10.dp))
            .background(if (ttt) c.raised else c.accentSoft)
            .padding(if (ttt) 4.dp else 5.dp),
        verticalArrangement = Arrangement.spacedBy(if (ttt) 4.dp else 5.dp),
    ) {
        for (r in 0 until s.rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(if (ttt) 4.dp else 5.dp)) {
                for (col in 0 until s.cols) {
                    val i = r * s.cols + col
                    val v = if (i == pending && s.cells[i] == 0) s.turn else s.cells[i]
                    val win = i in s.line
                    val tap = onPlay?.let { play -> { play(if (ttt) i else col) } }
                    Box(
                        Modifier
                            .size(cell.dp)
                            .clip(if (ttt) RoundedCornerShape(8.dp) else CircleShape)
                            .background(if (ttt) (if (win) c.accentSoft else c.surface) else c.surface)
                            .then(if (tap != null) Modifier.clickable(onClick = tap) else Modifier)
                            .semantics { contentDescription = "Row ${r + 1}, column ${col + 1}" + when (v) { 1 -> ", taken by the first player"; 2 -> ", taken by the second player"; else -> "" } }
                            .testTag("cell-$i"),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (v != 0) Piece(s.type, v, win, cell, fallFrom = if (ttt) 0 else r + 1, fresh = i == s.last || i == pending)
                    }
                }
            }
        }
    }
}

@Composable
private fun Piece(type: GameType, side: Int, win: Boolean, cell: Int, fallFrom: Int, fresh: Boolean) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val y = remember { Animatable(if (fresh && !reduced && type == GameType.C4) -fallFrom * (cell + 5f) else 0f) }
    val scale = remember { Animatable(if (fresh && !reduced && type == GameType.TTT) 0.3f else 1f) }
    LaunchedEffect(Unit) {
        launch { y.animateTo(0f, spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow)) }
        launch { scale.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium)) }
    }
    val pulse by animateFloatAsState(if (win) 1.12f else 1f, spring(dampingRatio = 0.4f), label = "win")
    val mod = Modifier.graphicsLayer {
        translationY = y.value * density
        scaleX = scale.value * pulse
        scaleY = scale.value * pulse
    }
    if (type == GameType.TTT) {
        Text(if (side == 1) "✕" else "◯", modifier = mod, fontSize = (cell * 0.55f).sp, fontWeight = FontWeight.Bold, color = if (side == 1) c.accentText else c.text)
    } else {
        Box(mod.size((cell - 4).dp).clip(CircleShape).background(if (side == 1) HopTheme.colors.game.discA else HopTheme.colors.game.discB))
    }
}

// ---- Hop Words --------------------------------------------------------------------

@Composable
private fun tileInk(s: Int?): Color = HopTheme.colors.game.let { g ->
    when (s) {
        2 -> g.onHit
        1 -> g.onNear
        else -> g.onMiss
    }
}

@Composable
private fun tileColor(s: Int?): Color {
    val c = HopTheme.colors
    // Each theme's ink on these stays at 4.5:1 or better (PaletteContrastTest).
    return when (s) {
        2 -> c.game.hit
        1 -> c.game.near
        0 -> c.game.miss
        else -> c.raised
    }
}

/** Everyone's colours (letters stay hidden). */
@Composable
private fun WordsMini(g: GameView.Words, me: FeedId?, names: Map<FeedId, String>) {
    val c = HopTheme.colors
    val answer = g.answer
    if (g.players.isEmpty()) {
        Text("Nobody has guessed yet", style = HopTheme.type.caption, color = c.secondary)
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        HopWords.ranking(g.players.values).take(3).forEach { p ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                p.guesses.forEach { w ->
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        HopWords.score(w, answer).forEach { s -> Box(Modifier.size(9.dp).clip(RoundedCornerShape(2.dp)).background(tileColor(s))) }
                    }
                    Spacer(Modifier.height(2.dp))
                }
                Text((if (p.feed == me) "You" else names[p.feed] ?: "?") + " " + p.result, style = HopTheme.type.caption, color = c.secondary)
            }
        }
    }
}

/**
 * #124: Hop Words full screen. My grid is centred in the space the keyboard leaves, sized to fit
 * it; the keyboard is pinned to the bottom, full width. Others' progress is one quiet line until
 * I'm done, then the board shows under my result.
 */
@Composable
private fun WordsBoard(chat: String, item: ChatItem, g: GameView.Words, me: FeedId?, names: Map<FeedId, String>, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val move = rememberGameMove(chat, item.id)
    val answer = g.answer
    val mine = g.players[me]
    var typed by remember { mutableStateOf("") }
    var notInList by remember { mutableStateOf(false) }
    val shake = remember { Animatable(0f) }
    val today = g.day == LocalDate.now(ZoneId.systemDefault())
    val canPlay = me != null && mine?.done != true && today
    val guesses = mine?.guesses.orEmpty()
    val others = HopWords.ranking(g.players.values).filter { it.feed != me }
    Column(modifier.fillMaxWidth().testTag("words-board"), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            if (today) "Today's word" else "The word for ${g.day}",
            style = HopTheme.type.caption,
            color = c.secondary,
            modifier = Modifier.padding(top = Space.xs),
        )
        if (canPlay && others.isNotEmpty()) {
            Text(
                others.take(3).joinToString(" · ") { "${names[it.feed] ?: "Someone"} ${it.result}" } + if (others.size > 3) " · ${others.size - 3} more" else "",
                style = HopTheme.type.caption,
                color = c.tertiary,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = Space.page).testTag("words-others"),
            )
        }
        // The grid: as big as fits (between 30 and 62 dp a tile), centred in what's left.
        androidx.compose.foundation.layout.BoxWithConstraints(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = Space.page, vertical = Space.s),
            contentAlignment = Alignment.Center,
        ) {
            val gap = 6.dp
            val byWidth = (maxWidth - gap * (HopWords.LENGTH - 1)) / HopWords.LENGTH
            val byHeight = (maxHeight - gap * (HopWords.TRIES - 1)) / HopWords.TRIES
            val tile = minOf(byWidth, byHeight).coerceIn(30.dp, 62.dp)
            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                for (row in 0 until HopWords.TRIES) {
                    val word = guesses.getOrNull(row)
                    val live = row == guesses.size && canPlay
                    val scores = word?.let { HopWords.score(it, answer) }
                    Row(
                        Modifier.graphicsLayer { translationX = if (live) shake.value * density else 0f },
                        horizontalArrangement = Arrangement.spacedBy(gap),
                    ) {
                        for (i in 0 until HopWords.LENGTH) {
                            val ch = word?.getOrNull(i) ?: if (live) typed.getOrNull(i) else null
                            Tile(ch, scores?.get(i), revealDelay = i * 90, size = tile)
                        }
                    }
                }
            }
        }
        if (!canPlay) {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(horizontal = Space.page).padding(bottom = Space.m),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when {
                    mine?.solved == true -> Text("Got it in ${mine.guesses.size} 🎉", style = HopTheme.type.headline, color = c.text)
                    mine?.left == true -> Text("You left this one", style = HopTheme.type.headline, color = c.text)
                    mine?.done == true -> Text("The word was ${answer.uppercase()}", style = HopTheme.type.headline, color = c.text)
                    !today -> Text("This one's over. Start today's from +", style = HopTheme.type.callout, color = c.secondary, textAlign = TextAlign.Center)
                }
                if (mine?.done == true && !mine.left) {
                    PlayfulButton(
                        "Share my grid",
                        {
                            scope.launch {
                                runCatching { container.backend.chatSend(chat, ChatSend(HopWords.share(g.day, g.answer, mine))) }
                                    .onSuccess { ChatApps.touched(chat); container.toast("Shared in the chat") }
                                    .onFailure { container.toast(it.friendly()) }
                            }
                        },
                        Modifier.padding(top = Space.s).testTag("words-share"),
                        tone = PlayfulTone.Soft,
                        small = true,
                    )
                }
                if (others.isNotEmpty()) {
                    Spacer(Modifier.height(Space.m))
                    Text("The board", style = HopTheme.type.label, color = c.secondary)
                    Spacer(Modifier.height(4.dp))
                    HopWords.ranking(g.players.values).forEachIndexed { i, p ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${i + 1}", style = HopTheme.type.label, color = c.tertiary, modifier = Modifier.width(24.dp))
                            Text(if (p.feed == me) "You" else names[p.feed] ?: "Someone", style = HopTheme.type.body, color = c.text, modifier = Modifier.weight(1f))
                            Text(p.result, style = HopTheme.type.body.copy(fontWeight = FontWeight.Medium), color = if (p.solved) c.text else c.secondary)
                        }
                    }
                }
            }
        } else {
            // A guess the card's content won't take is turned away here and no move is sent.
            // Five letters that aren't on the list get a word for it, since the row shaking at
            // a real word would look like a bug.
            if (notInList) {
                Text(
                    "Not in word list",
                    style = HopTheme.type.caption,
                    color = c.danger,
                    modifier = Modifier.padding(bottom = Space.xs).testTag("words-not-in-list"),
                )
            }
            Keyboard(
                used = guesses.flatMap { w -> w.toList().zip(HopWords.score(w, answer).toList()) }.groupBy({ it.first }, { it.second }).mapValues { e -> e.value.max() },
                onKey = { k -> haptics.tick(); notInList = false; if (typed.length < HopWords.LENGTH) typed += k },
                onDelete = { haptics.tick(); notInList = false; typed = typed.dropLast(1) },
                onEnter = {
                    val w = HopWords.valid(typed, g.card.content)
                    if (w == null) {
                        notInList = HopWords.clean(typed) != null
                        haptics.reject()
                        scope.launch { shake.animateTo(0f, androidx.compose.animation.core.keyframes { durationMillis = 360; -10f at 60; 10f at 120; -8f at 180; 6f at 240; -3f at 300 }) }
                    } else {
                        notInList = false
                        haptics.send()
                        move(JSONObject().put("g", "words").put("w", w))
                        typed = ""
                    }
                },
            )
        }
    }
}

@Composable
private fun Tile(ch: Char?, score: Int?, revealDelay: Int, size: androidx.compose.ui.unit.Dp = 48.dp) {
    val c = HopTheme.colors
    val bg by animateColorAsState(if (score == null) c.surface else tileColor(score), tween(260, delayMillis = revealDelay), label = "tile")
    val flip = remember { Animatable(0f) }
    LaunchedEffect(score) {
        if (score != null && !flip.isRunning) {
            flip.snapTo(90f)
            kotlinx.coroutines.delay(revealDelay.toLong())
            flip.animateTo(0f, tween(220))
        }
    }
    // The letter scales with the tile, not the font size setting: it must fit its square.
    val density = androidx.compose.ui.platform.LocalDensity.current
    val letter = with(density) { (size * 0.5f).toSp() }
    Box(
        Modifier
            .size(size)
            .graphicsLayer { rotationX = flip.value }
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .border(1.5.dp, if (score == null) (if (ch != null) c.secondary else c.hairline) else Color.Transparent, RoundedCornerShape(8.dp))
            .testTag("words-tile"),
        contentAlignment = Alignment.Center,
    ) {
        Text(ch?.uppercase().orEmpty(), style = HopTheme.type.title.copy(fontWeight = FontWeight.Bold, fontSize = letter, lineHeight = letter), color = if (score == null) c.text else tileInk(score))
    }
}

/** The keyboard: full width, big keys, Enter and delete at the ends of the last row. */
@Composable
private fun Keyboard(used: Map<Char, Int>, onKey: (Char) -> Unit, onDelete: () -> Unit, onEnter: () -> Unit) {
    val c = HopTheme.colors
    val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    Column(
        Modifier
            .fillMaxWidth()
            .background(c.surface)
            .padding(horizontal = 4.dp, vertical = 8.dp)
            .testTag("words-keyboard"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        rows.forEachIndexed { r, keys ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (r == 1) Spacer(Modifier.weight(0.5f))
                if (r == 2) Key("Enter", 1.6f, c.raised, c.text, "words-enter", small = true, onClick = onEnter)
                keys.forEach { k ->
                    val s = used[k]
                    Key(k.uppercase(), 1f, if (s == null) c.raised else tileColor(s), if (s == null) c.text else tileInk(s), "key-$k") { onKey(k) }
                }
                if (r == 2) Key("⌫", 1.6f, c.raised, c.text, "words-delete", onClick = onDelete)
                if (r == 1) Spacer(Modifier.weight(0.5f))
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Key(label: String, weight: Float, bg: Color, fg: Color, tag: String, small: Boolean = false, onClick: () -> Unit) {
    // Letters follow the font size setting up to what a key holds; "Enter" keeps to its key.
    val density = androidx.compose.ui.platform.LocalDensity.current
    val size = with(density) { if (small) 13.dp.toSp() else minOf(18.sp.toDp(), 22.dp).toSp() }
    Box(
        Modifier.weight(weight).height(56.dp).clip(RoundedCornerShape(8.dp)).background(bg).clickable(onClick = onClick).testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold, fontSize = size), color = fg, maxLines = 1, softWrap = false)
    }
}

// ---- Trivia -----------------------------------------------------------------------

@Composable
private fun QuizMini(g: GameView.Quiz, names: Map<FeedId, String>) {
    val c = HopTheme.colors
    if (g.players.isEmpty()) {
        Text("${Trivia.ROUND} questions · nobody has played yet", style = HopTheme.type.caption, color = c.secondary)
        return
    }
    g.players.values.sortedByDescending { it.score(g.round) }.take(4).forEach { p ->
        Text("${names[p.feed] ?: "Someone"}: " + if (p.left) "left" else if (p.done) "${p.score(g.round)}/${Trivia.ROUND}" else "playing…", style = HopTheme.type.caption, color = c.secondary)
    }
}

@Composable
private fun QuizBoard(chat: String, item: ChatItem, g: GameView.Quiz, me: FeedId?, names: Map<FeedId, String>) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    val move = rememberGameMove(chat, item.id)
    val mine = g.players[me]
    // An answer shows right or wrong for a moment before the next question.
    var picked by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    LaunchedEffect(picked) { if (picked != null) { kotlinx.coroutines.delay(900); picked = null } }
    val q = picked?.first ?: mine?.next ?: 0
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (me != null && (mine == null || !mine.done || picked != null)) {
            val question = g.round[q]
            Text("Question ${q + 1} of ${Trivia.ROUND}", style = HopTheme.type.caption, color = c.secondary)
            Spacer(Modifier.height(Space.s))
            Text(question.q, style = HopTheme.type.title, color = c.text, textAlign = TextAlign.Center, modifier = Modifier.testTag("trivia-question"))
            Spacer(Modifier.height(Space.l))
            question.choices.forEachIndexed { i, choice ->
                val reveal = picked?.first == q
                val bg = when {
                    reveal && i == question.answer -> c.game.hit
                    reveal && i == picked?.second -> c.game.wrong
                    else -> c.raised
                }
                val fg = when {
                    reveal && i == question.answer -> c.game.onHit
                    reveal && i == picked?.second -> c.game.onWrong
                    else -> c.text
                }
                val anim by animateColorAsState(bg, label = "choice")
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 5.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(anim)
                        .clickable(enabled = picked == null) {
                            if (i == question.answer) haptics.send() else haptics.reject()
                            picked = q to i
                            move(JSONObject().put("g", "trivia").put("q", q).put("a", i))
                        }
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                        .testTag("trivia-choice-$i"),
                ) { Text(choice, style = HopTheme.type.body, color = fg) }
            }
        } else {
            val score = mine?.score(g.round) ?: 0
            if (mine?.left == true) {
                Text("You left this round", style = HopTheme.type.headline, color = c.text)
            } else {
                Text("$score/${Trivia.ROUND}", style = HopTheme.type.display.copy(fontWeight = FontWeight.Bold), color = c.text)
                Text(if (score == Trivia.ROUND) "Perfect round 🧠" else "Round done", style = HopTheme.type.callout, color = c.secondary)
            }
        }
        if (g.players.isNotEmpty()) {
            Spacer(Modifier.height(Space.l))
            Text("Scores", style = HopTheme.type.label, color = c.secondary)
            g.players.values.sortedByDescending { it.score(g.round) }.forEach { p ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text(if (p.feed == me) "You" else names[p.feed] ?: "Someone", style = HopTheme.type.body, color = c.text, modifier = Modifier.weight(1f))
                    Text(if (p.left) "left" else if (p.done) "${p.score(g.round)}/${Trivia.ROUND}" else "playing…", style = HopTheme.type.body, color = c.secondary)
                }
            }
        }
    }
}

// ---- Full screen ------------------------------------------------------------------

/** The game, full screen: the board, whose move it is, the pair's score in a private chat, and Rematch. */
@Composable
internal fun GameScreen(chat: String, item: ChatItem, items: List<ChatItem>, me: FeedId?, names: Map<FeedId, String>, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    // fix091: my moves still on their way count on the board at once; a Hop Words card started
    // twice for the same day plays as one game.
    val outbox by container.gameOutbox.entries.collectAsState()
    val cards = remember(items) { gameCards(items) }
    val dups = remember(cards) { social.hop.data.GameSessions.duplicates(cards) }
    val also = remember(items, dups, item.id) {
        if (GameCard.of(item.author.feed, item.apps)?.type != GameType.WORDS) emptyList()
        else items.filter { dups[it.id] == item.id }.flatMap { d -> d.apps.filter { it.kind == ChatAppKind.GAME_MOVE } }
    }
    val g = item.withOutbox(outbox, me).game(also) ?: run { LaunchedEffect(Unit) { onDismiss() }; return }
    val delivery = social.hop.data.GameDelivery.mine(item.id, item.apps, outbox)
    val move = rememberGameMove(chat, item.id)
    val group = social.hop.data.model.ChatIds.isGroup(chat)
    val rematch: () -> Unit = {
        haptics.send()
        scope.launch {
            val flip = (g as? GameView.Chess)?.let { cg -> cg.game.colorOf(me) > 0 } ?: true
            runCatching { startGame(container, chat, g.card.type, creatorWhite = !flip || g !is GameView.Chess, perMove = g.card.perMove) }
                .onSuccess { GameOpen.request(chat, it.id); onDismiss() }
                .onFailure { container.toast(it.friendly()) }
        }
    }
    // #124: leave (resign, in chess) from the top bar, after a short confirm.
    val leave = g.leaveLabel(me, group)
    var menu by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    val doLeave: () -> Unit = {
        confirmLeave = false
        haptics.send()
        move(g.leaveMove(me))
    }
    // The big moment, when a game ends (or I finish my round) while it's open.
    val moment = g.moment(me)
    var shownMoment by remember(item.id) { mutableStateOf(moment) }
    var celebrating by remember { mutableStateOf<Pair<Moment, String?>?>(null) }
    LaunchedEffect(moment) {
        if (moment != null && shownMoment == null) celebrating = moment
        shownMoment = moment
    }
    // fix091: a game nobody has played in a while asks first: continue it, or abandon it and start a new one.
    val staleCard = remember(cards, item.id) { cards.firstOrNull { it.id == item.id }?.takeIf { leave != null && it.staleAt(GameClock.now(container)) } }
    var askStale by remember(item.id) { mutableStateOf(staleCard != null) }
    val abandon: () -> Unit = {
        askStale = false
        haptics.send()
        container.scope.launch {
            val left = container.gameOutbox.sendAndWait(chat, item.id, g.leaveMove(me))
            if (!left) {
                container.toast("Couldn't leave that game. Try again")
                return@launch
            }
            runCatching { startGame(container, chat, g.card.type, creatorWhite = g.card.creatorWhite, perMove = g.card.perMove) }
                .onSuccess { GameOpen.request(chat, it.id) }
                .onFailure { container.toast(it.friendly()) }
        }
    }
    var pending by remember { mutableStateOf(-1) }
    val movesSeen = (g as? GameView.Grid)?.s?.moves
    LaunchedEffect(movesSeen) { pending = -1 }
    FullScreen(onDismiss) {
        Box(Modifier.fillMaxSize().background(c.background)) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().testTag("game-screen")) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    HopIconButton(HopIcons.Close, "Close", onDismiss, modifier = Modifier.testTag("game-close"))
                    Text(
                        if (g is GameView.Words) "Hop Words #${HopWords.number(g.day)}" else g.card.type.title,
                        style = HopTheme.type.headline,
                        color = c.text,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (leave != null) {
                        Box {
                            HopIconButton(HopIcons.More, "More", { menu = true }, modifier = Modifier.testTag("game-more"))
                            social.hop.ui.components.HopMenu(menu, { menu = false }) {
                                social.hop.ui.components.HopMenuItem(leave, HopIcons.Leave, destructive = true) {
                                    menu = false
                                    confirmLeave = true
                                }
                            }
                        }
                    }
                }
                if (!group && me != null) {
                    val score = remember(items, me) {
                        GameStats.score(items.mapNotNull { i -> i.game()?.result(i.lastMoveTs()) }, me, System.currentTimeMillis())
                    }
                    if (score.mine + score.theirs + score.draws > 0) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = Space.page).testTag("game-score"), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            val bold = HopTheme.type.callout.copy(fontWeight = FontWeight.Bold)
                            Text("You ", style = HopTheme.type.callout, color = c.secondary)
                            CountUp(score.mine, style = bold, color = c.text)
                            Text(" – ", style = HopTheme.type.callout, color = c.secondary)
                            CountUp(score.theirs, style = bold, color = c.text)
                            Text(" ${names[chat] ?: "them"}" + (if (score.draws > 0) " · ${score.draws} drawn" else ""), style = HopTheme.type.callout, color = c.secondary)
                            if (score.streakDays >= 2) {
                                Spacer(Modifier.width(10.dp))
                                StreakFlame(score.streakDays)
                            }
                        }
                    }
                }
                // The move's ticks keep a line of their own from the start, so the first move doesn't push the board down.
                SteadySlot(
                    active = if (delivery == null) -1 else 0,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    { MoveStatusLine(delivery, onRetry = { mid -> haptics.send(); container.gameOutbox.retry(mid) }) },
                    { MoveStatusLine(social.hop.data.MoveState.Seen, onRetry = {}) },
                )
                if (g is GameView.Words) {
                    // Full screen: the grid centred, the keyboard pinned to the bottom.
                    WordsBoard(chat, item, g, me, names, Modifier.weight(1f))
                } else {
                    // The board and its controls as one block, centred when it fits, scrolling when it doesn't.
                    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        val fit = maxHeight
                        val width = maxWidth - Space.page * 2
                        Column(
                            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = fit).padding(horizontal = Space.page, vertical = Space.m),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            when (g) {
                                is GameView.Grid -> {
                                    val s = g.s
                                    Text(g.turnLine(me, names, if (group) null else chat, delivery), style = HopTheme.type.title, color = c.text, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = Space.m).testTag("game-turn"))
                                    val mine = me != null && s.canMove(me) && pending < 0
                                    // Tic-tac-toe cells fill the width up to 100 dp; Connect Four's seven columns fit any phone.
                                    val cell = if (g.card.type == GameType.TTT) ((width - 16.dp) / 3).coerceIn(64.dp, 100.dp) else ((width - 50.dp) / 7).coerceIn(30.dp, 48.dp)
                                    GridBoard(
                                        s,
                                        cell = cell.value.toInt(),
                                        onPlay = if (mine) {
                                            { at ->
                                                val target = s.target(at)
                                                if (target < 0) {
                                                    haptics.reject()
                                                } else {
                                                    haptics.tick()
                                                    pending = target
                                                    val next = if (s.turn == 1) s.player(2) else s.player(1)
                                                    move(JSONObject().put("g", g.card.type.id).put("at", at).put("next", next ?: "").put("ply", s.moves))
                                                }
                                            }
                                        } else {
                                            null
                                        },
                                        pending = pending,
                                    )
                                    // Under the board: nothing on my turn, "Waiting on…" on theirs, Rematch at the end.
                                    // One slot as tall as the tallest, so the centred board stays put as they swap.
                                    SteadySlot(
                                        active = when {
                                            s.over -> 1
                                            !mine && pending < 0 -> 0
                                            else -> -1
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        { WaitingFor(chat, item.id, g.card.type, waitingOn = s.player(s.turn), me = me, names = names) },
                                        { PlayfulButton("Rematch", rematch, Modifier.padding(top = Space.xl).testTag("game-rematch"), leading = "🔁") },
                                    )
                                }
                                is GameView.Quiz -> QuizBoard(chat, item, g, me, names)
                                is GameView.Chess -> ChessPlay(chat, item, g, me, names, onRematch = rematch, onResign = { confirmLeave = true }, boardMax = (fit - 330.dp).coerceIn(240.dp, width), delivery = delivery)
                                is GameView.Words -> Unit
                            }
                        }
                    }
                }
            }
            if (confirmLeave) LeaveConfirm(g, onLeave = doLeave, onKeep = { confirmLeave = false })
            if (askStale && staleCard != null) {
                StaleGamePrompt(g, idleDays = ((GameClock.now(container) - staleCard.lastPlayedAt()) / social.hop.data.GameSessions.DAY).toInt(), onContinue = { askStale = false }, onAbandon = abandon)
            }
            celebrating?.let { (m, title) ->
                val again = (g is GameView.Grid || g is GameView.Chess) && m != Moment.Win
                if (title != null) {
                    Celebrate(m, onDone = { celebrating = null }, title = title, action = if (again) "Rematch" to rematch else null)
                } else {
                    Celebrate(m, onDone = { celebrating = null }, action = if (again) "Rematch" to rematch else null)
                }
            }
        }
    }
}

/** When a game was last played (its newest record that isn't a ping), for the streak. */
internal fun ChatItem.lastMoveTs(): Long =
    apps.lastOrNull { r -> r.kind != ChatAppKind.GAME_MOVE || runCatching { !social.hop.data.GameRecords.isPing(JSONObject(r.data)) }.getOrDefault(true) }?.ts ?: ts

/**
 * #124: "Resign" (chess, when I'm playing) or "Leave game", or null when there's nothing for me
 * to leave: the game is over, I'm done, or in a group I'm not in it.
 */
internal fun GameView.leaveLabel(me: FeedId?, group: Boolean): String? {
    if (me == null) return null
    return when (this) {
        is GameView.Grid -> if (s.sideOf(me) != 0 && !s.over || !group && s.canLeave(me)) "Leave game" else null
        is GameView.Words -> players[me].let { p -> if (p?.done != true && (p != null || !group)) "Leave game" else null }
        is GameView.Quiz -> players[me].let { p -> if (p?.done != true && (p != null || !group)) "Leave game" else null }
        is GameView.Chess -> when {
            game.over -> null
            game.colorOf(me) != 0 -> "Resign"
            !group && (game.white == null || game.black == null) -> "Leave game"
            else -> null
        }
    }
}

/** The record that leaves: a chess player resigns (which every version reads); anyone else leaves. */
internal fun GameView.leaveMove(me: FeedId?): JSONObject =
    social.hop.data.GameRecords.stamp(
        if (this is GameView.Chess && game.colorOf(me) != 0) JSONObject().put("g", "chess").put("resign", true) else social.hop.data.GameRecords.leave(card.type),
        ply(),
    )

/** "Leave this game?" over the game screen. */
@Composable
private fun LeaveConfirm(g: GameView, onLeave: () -> Unit, onKeep: () -> Unit) {
    val c = HopTheme.colors
    val chess = g is GameView.Chess && g.game.white != null && g.game.black != null
    Box(
        Modifier
            .fillMaxSize()
            .background(c.scrim)
            .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null, onClick = onKeep)
            .padding(Space.l),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .widthIn(max = 340.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(c.surface)
                .border(1.dp, c.hairline, RoundedCornerShape(24.dp))
                .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) {}
                .padding(Space.l)
                .testTag("game-leave-confirm"),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(if (chess) "Resign this game?" else "Leave this game?", style = HopTheme.type.headline, color = c.text, textAlign = TextAlign.Center)
            Spacer(Modifier.height(Space.xs))
            Text(
                when (g) {
                    is GameView.Chess -> if (chess) "The game ends and the other player wins." else "The game ends for everyone."
                    is GameView.Grid -> "The game ends for everyone. It won't count in your score."
                    else -> "Your round ends here. The others can keep playing."
                },
                style = HopTheme.type.callout,
                color = c.secondary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(Space.l))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PlayfulButton("Keep playing", onKeep, Modifier.testTag("game-leave-keep"), tone = PlayfulTone.Soft, small = true)
                PlayfulButton(if (chess) "Resign" else "Leave", onLeave, Modifier.testTag("game-leave-yes"), tone = PlayfulTone.Danger, small = true)
            }
        }
    }
}

/** How a game went for [me], once it's settled for me: null while it's still going. */
internal fun GameView.moment(me: FeedId?): Pair<Moment, String?>? {
    if (me == null) return null
    return when (this) {
        is GameView.Grid -> when {
            s.winner != 0 && s.player(s.winner) == me -> Moment.Win to null
            s.winner != 0 && s.sideOf(me) != 0 -> Moment.Loss to null
            s.draw && s.sideOf(me) != 0 -> Moment.Draw to null
            else -> null
        }
        is GameView.Chess -> game.end?.let { e ->
            when {
                game.colorOf(me) == 0 || e.abandoned -> null
                e.winner == me -> Moment.Win to null
                e.winner == null -> Moment.Draw to null
                else -> Moment.Loss to null
            }
        }
        is GameView.Words -> players[me]?.takeIf { it.done && !it.left }?.let { p -> if (p.solved) Moment.Win to "Got it in ${p.guesses.size}" else Moment.Loss to "So close" }
        is GameView.Quiz -> players[me]?.takeIf { it.done && !it.left }?.let { p ->
            val n = p.score(round)
            if (n >= 3) Moment.Win to "$n/${Trivia.ROUND}!" else Moment.Draw to "$n/${Trivia.ROUND}"
        }
    }
}

/** A game to open full screen once its chat has it loaded (just started, or today's Hop Words). */
internal object GameOpen {
    private val _pending = kotlinx.coroutines.flow.MutableStateFlow<Pair<String, String>?>(null)
    val pending: kotlinx.coroutines.flow.StateFlow<Pair<String, String>?> = _pending

    fun request(chat: String, id: String) {
        _pending.value = chat to id
    }

    fun clear() {
        _pending.value = null
    }
}

/**
 * The other side of a move: the friends waiting with a soft pulse, and a way to get the game
 * going: in a private chat a ping to them, in a group an invite to whoever wants to play.
 */
@Composable
internal fun WaitingFor(chat: String, cardId: String, type: GameType, waitingOn: FeedId?, me: FeedId?, names: Map<FeedId, String>, modifier: Modifier = Modifier, compact: Boolean = false) {
    val c = HopTheme.colors
    val ping = rememberGameMove(chat, cardId)
    val group = social.hop.data.model.ChatIds.isGroup(chat)
    val who = waitingOn ?: if (group) null else chat
    val name = who?.let { names[it] } ?: if (group) null else "them"
    var sent by remember(chat, type) { mutableStateOf(false) }
    val reduced = HopTheme.reducedMotion
    // Read in the draw phase only, so the pulse never recomposes the screen.
    val pulse: androidx.compose.runtime.State<Float> = if (reduced) {
        remember { mutableStateOf(1f) }
    } else {
        val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "wait")
        t.animateFloat(
            1f, 1.05f,
            androidx.compose.animation.core.infiniteRepeatable(tween(900), androidx.compose.animation.core.RepeatMode.Reverse),
            label = "pulse",
        )
    }
    Column(modifier.fillMaxWidth().padding(top = if (compact) Space.s else Space.xl).testTag("game-waiting"), horizontalAlignment = Alignment.CenterHorizontally) {
        // TODO(mascot): swap in ui/mascot's waiting pose once lane/mascot lands.
        social.hop.ui.components.CheeringFriends(cheering = false, size = if (compact) 48.dp else 72.dp, modifier = Modifier.graphicsLayer { scaleX = pulse.value; scaleY = pulse.value })
        Spacer(Modifier.height(Space.s))
        Text(
            if (name == null) "Anyone here can take the other side" else "Waiting on ${name.replaceFirstChar { it.uppercase() }}…",
            style = HopTheme.type.callout,
            color = c.secondary,
        )
        Spacer(Modifier.height(Space.m))
        PlayfulButton(
            when {
                sent -> "Sent"
                name == null -> "Invite to play"
                else -> "Ping ${name.replaceFirstChar { it.uppercase() }}"
            },
            {
                // #124: a record on the game, not a chat message: it shows as one line per game
                // that counts up, and alerts only the person whose move it is.
                sent = true
                ping(social.hop.data.GameRecords.ping(type, who))
            },
            Modifier.testTag("game-invite"),
            tone = PlayfulTone.Soft,
            small = true,
            enabled = !sent,
            leading = if (name == null) "📣" else "👋",
        )
    }
}

/** Draws full-screen surfaces in place instead of in a window (JVM screenshot tests). */
internal val LocalInlineFullScreen = androidx.compose.runtime.staticCompositionLocalOf { false }

/** A full-screen surface over the app (a game, a doodle), or in place under [LocalInlineFullScreen]. */
@Composable
internal fun FullScreen(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    if (LocalInlineFullScreen.current) {
        Box(Modifier.fillMaxSize()) { content() }
    } else {
        Dialog(onDismissRequest = onDismiss, properties = social.hop.platform.edgeToEdgeDialog()) {
            // A dialog is its own window: export test tags here too, for UI automation.
            Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) { content() }
        }
    }
}

// ---- fix091: delivery, one game per chat, stale games ----------------------------

/** The game cards in [items], for [social.hop.data.GameSessions]. */
internal fun gameCards(items: List<ChatItem>): List<social.hop.data.GameSessions.Card> = items.mapNotNull { i ->
    if (i.appCard != ChatAppKind.GAME || i.removed) return@mapNotNull null
    val card = GameCard.of(i.author.feed, i.apps) ?: return@mapNotNull null
    social.hop.data.GameSessions.Card(i.id, i.author.feed, i.ts, card, i.apps) { t ->
        val upTo = if (t == Long.MAX_VALUE) i else i.copy(apps = i.apps.filter { it.ts <= t || it.kind != ChatAppKind.GAME_MOVE })
        upTo.game()?.going() == true
    }
}

/** Is the game still going: nobody has won or left, or (words, trivia) someone in it isn't done. */
internal fun GameView.going(): Boolean = when (this) {
    is GameView.Grid -> !s.over
    is GameView.Chess -> !game.over
    is GameView.Words -> true
    is GameView.Quiz -> players.isEmpty() || players.values.any { !it.done }
}

/**
 * The turn line, with my newest move's delivery: until the person whose turn it is has it on
 * their phone, "Waiting for Maya to get your move"; then the usual "Maya's turn".
 */
internal fun GameView.turnLine(me: FeedId?, names: Map<FeedId, String>, dm: FeedId?, delivery: social.hop.data.MoveState?): String {
    val base = status(me, names, dm)
    if (me == null || delivery == null) return base
    val waitingOn: FeedId? = when (this) {
        is GameView.Grid -> if (!s.over && s.sideOf(me) != 0 && !s.canMove(me)) s.player(s.turn) ?: dm ?: "" else null
        is GameView.Chess -> if (!game.over && game.colorOf(me) != 0 && !game.canMove(me)) game.playerOf(game.position.side) ?: dm ?: "" else null
        else -> null
    }
    if (waitingOn == null) return base
    val who = waitingOn.takeIf { it.isNotEmpty() }
    if (delivery is social.hop.data.MoveState.Failed) return "Your move didn't send"
    if (social.hop.data.GameDelivery.reached(delivery, who)) return base
    val name = who?.let { names[it] }?.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() }
    return if (name != null) "Waiting for $name to get your move" else "Waiting for the others to get your move"
}

/** Now, for stale games (the app's clock). Debug builds can move it forward: `adb shell setprop debug.hop.games_days_ahead 4`. */
internal object GameClock {
    fun now(container: social.hop.AppContainer): Long = container.clock() + daysAhead() * social.hop.data.GameSessions.DAY

    private fun daysAhead(): Long {
        if (!social.hop.HopBuild.debug) return 0
        return runCatching {
            val c = Class.forName("android.os.SystemProperties")
            (c.getMethod("get", String::class.java, String::class.java).invoke(null, "debug.hop.games_days_ahead", "0") as String).toLong()
        }.getOrDefault(0L)
    }
}

/** My newest move's state: "Your move ✓✓ Delivered", or "Your move didn't send" with Retry. */
@Composable
internal fun MoveStatusLine(state: social.hop.data.MoveState?, onRetry: (String) -> Unit, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    when (state) {
        null -> Unit
        is social.hop.data.MoveState.Failed -> Row(
            modifier.padding(horizontal = Space.page, vertical = 4.dp).testTag("game-move-failed"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Your move didn't send", style = HopTheme.type.callout, color = c.danger, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(10.dp))
            PlayfulButton("Retry", { onRetry(state.mid) }, Modifier.testTag("game-retry"), tone = PlayfulTone.Soft, small = true)
        }
        else -> {
            val tick = when (state) {
                social.hop.data.MoveState.Sent -> social.hop.data.model.ChatTick.Sent
                is social.hop.data.MoveState.Delivered -> if (state.to.isEmpty()) social.hop.data.model.ChatTick.Sent else social.hop.data.model.ChatTick.Delivered
                social.hop.data.MoveState.Seen -> social.hop.data.model.ChatTick.Seen
                else -> social.hop.data.model.ChatTick.Pending
            }
            val label = social.hop.data.GameDelivery.label(state)
            val text = if (state == social.hop.data.MoveState.Sending) "Sending your move" else "Move " + label.replaceFirstChar { it.lowercase() }
            Row(
                modifier.padding(horizontal = Space.page, vertical = 4.dp).semantics(mergeDescendants = true) { contentDescription = "Move: $label" }.testTag("game-move-state"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Ticks(tick, seenText = false)
                Spacer(Modifier.width(6.dp))
                Text(text, style = HopTheme.type.caption, color = c.secondary)
            }
        }
    }
}

/**
 * Shows [states]`[active]` (or nothing, when [active] is out of range) in a box as big as the
 * largest of them, so swapping one for another, say "Waiting on Sam" for nothing once it's my turn,
 * never moves what's around it. The ones not showing are measured but not placed, drawn or heard.
 */
@Composable
internal fun SteadySlot(active: Int, modifier: Modifier = Modifier, vararg states: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(
        content = {
            states.forEachIndexed { i, state ->
                Box(if (i == active) Modifier else Modifier.clearAndSetSemantics {}) { state() }
            }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.measure(loose) }
        val w = (placeables.maxOfOrNull { it.width } ?: 0).coerceIn(constraints.minWidth, constraints.maxWidth)
        val h = (placeables.maxOfOrNull { it.height } ?: 0).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(w, h) {
            placeables.getOrNull(active)?.let { it.place((w - it.width) / 2, (h - it.height) / 2) }
        }
    }
}

/** A card started twice: a short note that opens the game it continues in. */
@Composable
internal fun DuplicateGameNote(type: GameType, onOpen: () -> Unit) {
    GameNoticeLine("Started twice, continuing in the other game", type, "game-duplicate", onOpen)
}

/** "This game has been quiet for 4 days": continue it, or abandon it and start a new one. */
@Composable
internal fun StaleGamePrompt(g: GameView, idleDays: Int, onContinue: () -> Unit, onAbandon: () -> Unit) {
    val c = HopTheme.colors
    Box(
        Modifier
            .fillMaxSize()
            .background(c.scrim)
            .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null, onClick = onContinue)
            .padding(Space.l),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .widthIn(max = 340.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(c.surface)
                .border(1.dp, c.hairline, RoundedCornerShape(24.dp))
                .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) {}
                .padding(Space.l)
                .testTag("game-stale"),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("This game has gone quiet", style = HopTheme.type.headline, color = c.text, textAlign = TextAlign.Center)
            Spacer(Modifier.height(Space.xs))
            Text(
                (if (idleDays <= 1) "Nothing has been played in a day." else "Nothing has been played for $idleDays days.") +
                    if (g is GameView.Chess) " Abandoning it counts as resigning." else " Abandoning it ends it for everyone.",
                style = HopTheme.type.callout,
                color = c.secondary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(Space.l))
            PlayfulButton("Continue this game", onContinue, Modifier.fillMaxWidth().testTag("game-stale-continue"), small = true)
            Spacer(Modifier.height(10.dp))
            PlayfulButton("Abandon and start new", onAbandon, Modifier.fillMaxWidth().testTag("game-stale-abandon"), tone = PlayfulTone.Soft, small = true)
        }
    }
}
