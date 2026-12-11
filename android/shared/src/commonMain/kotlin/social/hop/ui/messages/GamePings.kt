package social.hop.ui.messages

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import social.hop.data.GameCard
import social.hop.data.GameRecords
import social.hop.data.GameType
import social.hop.data.model.ChatAppKind
import social.hop.data.model.ChatItem
import social.hop.data.model.FeedId
import social.hop.ui.theme.HopTheme

/**
 * #124: pings and leaves on a game, as quiet lines in the chat. A ping is a record on the game
 * card ([GameRecords.ping]); 0.9 sent a text ("Your move 🎮") instead, which still reads as a
 * ping of the newest game above it. Consecutive pings fold into one line per game
 * ([ChatRow.GamePings]) that counts up in place.
 */
data class GameNotice(
    /** The game card's message id. */
    val card: String,
    val type: GameType,
    val from: FeedId,
    val fromMe: Boolean,
    /** Who was pinged: a feed, [GameRecords.ANYONE], or null when unknown (a 0.9 text ping). */
    val to: String?,
    val ts: Long,
    val key: String,
)

internal object GameNotices {
    /** The texts 0.9 sent as pings. */
    const val LEGACY_PING = "Your move 🎮"

    fun isLegacyPing(item: ChatItem): Boolean {
        val t = item.text ?: return false
        if (item.removed || item.media.isNotEmpty() || item.sharedPost != null || item.appCard != null || item.jam != null || item.event != null || item.nudge) return false
        return t == LEGACY_PING || (t.startsWith("Who's up for ") && t.endsWith("Tap the game above to play 🎮"))
    }

    private fun isLegacyInvite(item: ChatItem): Boolean = item.text?.startsWith("Who's up for ") == true

    /** The pings on the game cards in [items] (records), and 0.9 text pings with the game each is about. */
    fun pings(items: List<ChatItem>): Pair<List<GameNotice>, Map<String, GameNotice>> {
        val records = ArrayList<GameNotice>()
        val legacy = HashMap<String, GameNotice>()
        var lastGame: Pair<ChatItem, GameType>? = null
        for (item in items) {
            if (item.appCard == ChatAppKind.GAME && !item.removed) {
                val type = GameCard.of(item.author.feed, item.apps)?.type ?: continue
                lastGame = item to type
                for (r in item.apps) {
                    if (r.kind != ChatAppKind.GAME_MOVE) continue
                    val m = runCatching { JSONObject(r.data) }.getOrNull() ?: continue
                    if (!GameRecords.isPing(m)) continue
                    val to = m.optString("next").ifEmpty { GameRecords.ANYONE }
                    records += GameNotice(item.id, type, r.author, r.fromMe, to, r.ts, "ping-${item.id}-${r.author}-${r.seq}")
                }
                continue
            }
            val game = lastGame ?: continue
            if (isLegacyPing(item)) {
                legacy[item.id] = GameNotice(
                    game.first.id, game.second, item.author.feed, item.fromMe,
                    if (isLegacyInvite(item)) GameRecords.ANYONE else null, item.ts, item.id,
                )
            }
        }
        return records to legacy
    }

    /** Leaves (and resignations) on the game cards in [items] that their game accepted. */
    fun leaves(items: List<ChatItem>): List<GameLeave> {
        val out = ArrayList<GameLeave>()
        for (item in items) {
            if (item.appCard != ChatAppKind.GAME || item.removed) continue
            val g = item.game() ?: continue
            val leavers = when (g) {
                is GameView.Words -> g.players.values.filter { it.left }.map { it.feed }
                is GameView.Quiz -> g.players.values.filter { it.left }.map { it.feed }
                else -> listOfNotNull(g.leftBy())
            }
            for (who in leavers) {
                val rec = item.apps.firstOrNull { r ->
                    r.kind == ChatAppKind.GAME_MOVE && r.author == who &&
                        runCatching { JSONObject(r.data) }.getOrNull()?.let { GameRecords.isLeave(it) || it.optBoolean("resign") } == true
                } ?: continue
                out += GameLeave(item.id, g.card.type, who, rec.fromMe, resigned = g is GameView.Chess && g.game.end?.abandoned == false, ts = rec.ts, key = "left-${item.id}-${rec.seq}")
            }
        }
        return out
    }
}

/** Someone left (or resigned) a game. */
data class GameLeave(val card: String, val type: GameType, val who: FeedId, val fromMe: Boolean, val resigned: Boolean, val ts: Long, val key: String)

/** Who left a game that's over because they left (or resigned). Words and trivia: the newest leaver. */
internal fun GameView.leftBy(): FeedId? = when (this) {
    is GameView.Grid -> s.leftBy
    is GameView.Chess -> game.end?.takeIf { it.reason == social.hop.data.ChessGame.Reason.RESIGN || it.reason == social.hop.data.ChessGame.Reason.LEFT }?.by
    is GameView.Words -> players.values.lastOrNull { it.left }?.feed
    is GameView.Quiz -> players.values.lastOrNull { it.left }?.feed
}

/** "Maya pinged you 4 times", "You pinged Maya", "Maya asked for a player 2 times". [peer]: a private chat's other person. */
internal fun pingText(pings: List<GameNotice>, me: FeedId?, names: Map<FeedId, String>, peer: FeedId?): String {
    fun name(f: FeedId) = if (f == me) "you" else names[f]?.takeIf { it.isNotBlank() && it != "you" } ?: "someone"
    val senders = pings.map { it.from }.distinct()
    val who = when (senders.size) {
        1 -> name(senders[0])
        2 -> "${name(senders[0])} and ${name(senders[1])}"
        else -> "${name(senders[0])} and ${senders.size - 1} others"
    }.replaceFirstChar { it.uppercase() }
    // A 0.9 ping in a private chat was always for the other person.
    val targets = pings.map { p -> p.to ?: peer?.let { if (p.from == me) it else me } }.distinct()
    val n = pings.size
    val times = if (n > 1) " $n times" else ""
    val target = targets.singleOrNull()
    return when {
        target == GameRecords.ANYONE -> "$who asked for a player$times"
        target != null -> "$who pinged ${name(target)}$times"
        n > 1 -> "$who sent $n pings"
        else -> "$who sent a ping"
    }
}

/** "Maya left the game", "You resigned". */
internal fun leaveText(l: GameLeave, me: FeedId?, names: Map<FeedId, String>): String {
    val who = if (l.who == me) "You" else (names[l.who]?.takeIf { it.isNotBlank() && it != "you" } ?: "Someone").replaceFirstChar { it.uppercase() }
    return if (l.resigned) "$who resigned" else "$who left the game"
}

/** The game's tag on a notice line: its emoji and name. Opens the game. */
@Composable
private fun GameTag(type: GameType, onOpen: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier
            .clip(CircleShape)
            .background(c.raised)
            .clickable(role = Role.Button, onClickLabel = "Open ${type.title}", onClick = onOpen)
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .testTag("game-notice-tag"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(type.emoji, style = HopTheme.type.caption)
        Spacer(Modifier.width(4.dp))
        Text(type.title, style = HopTheme.type.caption.copy(fontWeight = FontWeight.Medium), color = HopTheme.colors.text, maxLines = 1)
    }
}

/** A centred notice line about a game, with its tag; the whole line opens the game. */
@Composable
internal fun GameNoticeLine(text: String, type: GameType, tag: String, onOpen: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .testTag(tag),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = HopTheme.type.caption,
            color = c.secondary,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f, fill = false)
                .widthIn(max = 260.dp)
                .clip(CircleShape)
                .clickable(onClick = onOpen)
                .padding(horizontal = 6.dp, vertical = 4.dp)
                .testTag("game-notice-text"),
        )
        Text("·", style = HopTheme.type.caption, color = c.tertiary)
        Spacer(Modifier.width(6.dp))
        GameTag(type, onOpen)
    }
}
