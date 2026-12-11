package social.hop.ui.jam

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import social.hop.data.model.ChatItem
import social.hop.jam.JamResolver
import social.hop.jam.JamSource
import social.hop.jam.MusicLibraryState
import social.hop.jam.PlaylistCard
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIcons
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme

/** Songs the card lists under its name. */
private const val CARD_SONGS = 3

/**
 * #125: a playlist someone shared into this chat: its cover, name and size, the first songs, and
 * Save (into my library) and Play in a Jam (this chat's Jam, or the one I'm in).
 */
@Composable
fun PlaylistCardFor(chat: String, item: ChatItem, card: PlaylistCard) {
    val container = LocalAppContainer.current
    val lib by container.music.state.collectAsStateWithLifecycle()
    val jam by container.jam.jam.collectAsStateWithLifecycle()
    val actives by container.jam.activeInChat.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    PlaylistCardView(
        item,
        card,
        saved = isSaved(lib, card),
        saving = saving,
        inJam = jam != null,
        onSave = {
            val source = card.source
            if (!card.complete && source != null) {
                // The card carries the first songs; the rest come from the YouTube playlist.
                saving = true
                scope.launch {
                    runCatching { container.music.import(JamSource.YouTubePlaylist(source), JamResolver()) }
                        .onSuccess { p -> container.music.rename(p.id, card.name); container.toast("Saved “${card.name}” to your music") }
                        .onFailure {
                            container.music.createPlaylist(card.name, card.songs, source)
                            container.toast("Saved the first ${card.songs.size} songs: ${it.friendly()}")
                        }
                    saving = false
                }
            } else {
                val p = container.music.createPlaylist(card.name, card.songs, source)
                container.toast(if (p == null) "You have too many playlists. Remove one first." else "Saved “${p.name}” to your music")
            }
        },
        onPlay = {
            // Saved here already: the whole playlist (a card carries only the first songs).
            val tracks = (savedCopy(lib, card)?.songs ?: card.songs).inputs()
            if (jam != null) {
                container.jam.add(tracks)
                container.jam.expanded.value = true
            } else {
                container.jam.startOrJoin(chat, card.name.take(social.hop.data.model.JamLimits.TITLE_MAX_CHARS), actives[chat], tracks)
            }
        },
    )
}

/**
 * Saved already: one of my playlists came from the same YouTube playlist, or (made on a phone)
 * has this name and starts with these songs. YouTube may list an imported playlist a little
 * differently to each phone, so the source is what counts when there is one.
 */
internal fun isSaved(lib: MusicLibraryState, card: PlaylistCard): Boolean = savedCopy(lib, card) != null

/** My saved copy of [card]'s playlist, if I have one. */
internal fun savedCopy(lib: MusicLibraryState, card: PlaylistCard): social.hop.jam.Playlist? = lib.playlists.firstOrNull { p ->
    if (card.source != null) {
        p.source == card.source
    } else {
        p.name.startsWith(card.name) && p.songs.take(card.songs.size).map { it.videoId } == card.songs.map { it.videoId }
    }
}

@Composable
internal fun PlaylistCardView(
    item: ChatItem,
    card: PlaylistCard,
    saved: Boolean,
    saving: Boolean = false,
    inJam: Boolean = false,
    onSave: () -> Unit = {},
    onPlay: () -> Unit = {},
) {
    val c = HopTheme.colors
    Column(
        Modifier
            .widthIn(max = 300.dp)
            .fillMaxWidth(0.82f)
            .clip(RoundedCornerShape(20.dp))
            .background(c.surface)
            .border(1.dp, c.hairline, RoundedCornerShape(20.dp))
            .padding(14.dp)
            .testTag("playlist-card"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlaylistCover(card.songs, 64.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Playlist", style = HopTheme.type.caption, color = c.secondary)
                Text(card.name, style = HopTheme.type.callout.copy(fontWeight = FontWeight.SemiBold), color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    social.hop.jam.songCount(card.count) + if (item.fromMe) " · you shared it" else "",
                    style = HopTheme.type.caption,
                    color = c.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (card.songs.isNotEmpty()) Spacer(Modifier.height(8.dp))
        for (s in card.songs.take(CARD_SONGS)) {
            Text(
                listOf(s.title, s.artist).filter { it.isNotBlank() }.joinToString(" · "),
                style = HopTheme.type.caption,
                color = c.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(vertical = 1.dp),
            )
        }
        if (card.count > CARD_SONGS) {
            Text("and ${card.count - CARD_SONGS} more", style = HopTheme.type.caption, color = c.tertiary)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(
                when {
                    saving -> "Saving…"
                    saved -> "Saved"
                    else -> "Save"
                },
                onSave,
                Modifier.weight(1f).testTag("playlist-card-save"),
                style = ButtonStyle.Outline,
                small = true,
                enabled = !saved && !saving,
                leading = if (saved) HopIcons.Check else HopIcons.Bookmark,
            )
            PillButton(
                if (inJam) "Add" else "Play",
                onPlay,
                Modifier.weight(1f).testTag("playlist-card-play"),
                style = ButtonStyle.Accent,
                small = true,
                enabled = card.songs.isNotEmpty(),
                leading = if (inJam) HopIcons.Plus else HopIcons.Jam,
            )
        }
    }
}
