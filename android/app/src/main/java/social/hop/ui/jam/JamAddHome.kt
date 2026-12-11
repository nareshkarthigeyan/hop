package social.hop.ui.jam

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import social.hop.data.model.JamTrackInput
import social.hop.jam.MusicLibraryState
import social.hop.jam.PlayedSong
import social.hop.jam.Song
import social.hop.jam.songCount
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme

/** Where the add sheet is, while its search field is empty (#125). */
internal sealed interface AddPage {
    data object Home : AddPage
    data object Library : AddPage
    data object Saved : AddPage
    data object Recent : AddPage
    data object Friends : AddPage
    data class OpenPlaylist(val id: String) : AddPage
}

/** What the add sheet offers while nothing is typed. */
internal data class AddHomeData(
    /** The song the suggestions play on from (the last one queued); null with an empty queue. */
    val seedTitle: String?,
    /** Null while YouTube is asked; empty when it has nothing or couldn't be reached (hidden). */
    val suggestions: List<JamTrackInput>?,
    val library: MusicLibraryState,
    /** Video ids in the queue now (their + shows done). */
    val queued: Set<String>,
    val canControl: Boolean,
)

/** What the add sheet's songs do. */
internal class AddHomeActions(
    val add: (List<JamTrackInput>, next: Boolean) -> Unit = { _, _ -> },
    val toggleSave: (Song) -> Unit = {},
    val addToPlaylist: (List<Song>) -> Unit = {},
)

/** Rows each section shows before "See all". */
private const val SECTION_ROWS = 4

/**
 * The add sheet with an empty field: "Because <song>" (YouTube's radio for it), my playlists,
 * Saved songs, Recently played and songs friends played in Jams I was in; each opens to all of
 * it, and Library has the rest (Import from link). Long-press a song to save it, put it in a
 * playlist, or pick several and add them together.
 */
@Composable
internal fun ColumnScope.JamAddHome(
    data: AddHomeData,
    actions: AddHomeActions,
    page: AddPage,
    onPage: (AddPage) -> Unit,
    selection: Set<String>?,
    onSelection: (Set<String>?) -> Unit,
    /** Library's import (a slot: screenshots draw it without the network). */
    importRow: @Composable () -> Unit = {},
) {
    val c = HopTheme.colors
    val lib = data.library
    val suggestions = data.suggestions.orEmpty().map { Song.of(it) }
    // Every song on screen, to add the ones picked.
    val known = remember(data) {
        LinkedHashMap<String, Song>().apply {
            (suggestions + lib.playlists.flatMap { it.songs } + lib.saved + lib.recent.map { it.song }).forEach { putIfAbsent(it.videoId, it) }
        }
    }

    @Composable
    fun SongItem(song: Song, suggested: Boolean = false, subtitle: String? = null) {
        val picked = selection?.contains(song.videoId)
        SongRow(
            song,
            Modifier.testTag("jam-home-song"),
            subtitle = subtitle ?: songLine(song.artist, song.durationMs),
            suggested = suggested,
            selected = picked,
            added = song.videoId in data.queued,
            onTap = if (picked != null) ({ onSelection(if (picked) selection - song.videoId else selection + song.videoId) }) else null,
            onPlayNext = if (data.canControl) ({ actions.add(listOf(song.toInput()), true) }) else null,
            onAdd = { actions.add(listOf(song.toInput()), false) },
            menu = if (selection != null) null else { close ->
                social.hop.ui.components.HopMenuItem("Select", HopIcons.Check) { close(); onSelection(setOf(song.videoId)) }
                SongMenuItems(song, song.videoId in lib.savedIds, close, { actions.toggleSave(song) }, { actions.addToPlaylist(listOf(song)) })
            },
        )
    }

    fun LazyListScope.songs(list: List<Song>, key: String, suggested: Boolean = false) {
        itemsIndexed(list, key = { i, it -> "$key-$i-${it.videoId}" }) { _, it -> SongItem(it, suggested) }
    }

    fun LazyListScope.played(list: List<PlayedSong>, key: String, friends: Boolean) {
        itemsIndexed(list, key = { i, it -> "$key-$i-${it.song.videoId}" }) { _, p ->
            SongItem(p.song, subtitle = if (friends && p.by.isNotBlank()) "${p.by} played it · ${songLine(p.song.artist, p.song.durationMs)}" else null)
        }
    }

    @Composable
    fun Back(title: String) {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            HopIconButton(HopIcons.Back, "Back", { onPage(AddPage.Home); onSelection(null) }, modifier = Modifier.testTag("jam-home-back"))
            Spacer(Modifier.width(4.dp))
            Text(title, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
    }

    androidx.compose.foundation.layout.Column(Modifier.weight(1f, fill = false)) {
        when (page) {
            is AddPage.OpenPlaylist -> lib.playlist(page.id)?.let { Back(it.name) }
            AddPage.Library -> Back("Library")
            AddPage.Saved -> Back("Saved songs")
            AddPage.Recent -> Back("Recently played")
            AddPage.Friends -> Back("From your Jams with friends")
            AddPage.Home -> Unit
        }
        LazyColumn(Modifier.fillMaxWidth().testTag("jam-add-home"), contentPadding = PaddingValues(bottom = 8.dp)) {
            when (page) {
                AddPage.Home -> {
                    if (data.seedTitle != null && data.suggestions == null) {
                        item("because") { SongsHeader("Because ${data.seedTitle}") }
                        item("loading") { SongsLoading() }
                    } else if (data.seedTitle != null && suggestions.isNotEmpty()) {
                        item("because") { SongsHeader("Because ${data.seedTitle}", Modifier.testTag("jam-because")) }
                        songs(suggestions.take(social.hop.jam.JamRadio.SHEET_ROWS), "because", suggested = true)
                    }
                    item("playlists") { SongsHeader("Your playlists", action = "Library") { onPage(AddPage.Library) } }
                    if (lib.playlists.isEmpty()) {
                        item("playlists-empty") { SongsEmpty("Make one from any song's menu, or import one in Library.") }
                    } else {
                        item("playlist-row") {
                            LazyRow(Modifier.fillMaxWidth().testTag("jam-home-playlists"), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                items(lib.playlists, key = { it.id }) { p -> PlaylistTile(p, { onPage(AddPage.OpenPlaylist(p.id)) }) }
                            }
                        }
                    }
                    if (lib.saved.isNotEmpty()) {
                        item("saved") { SongsHeader("Saved songs", action = if (lib.saved.size > SECTION_ROWS) "See all" else null) { onPage(AddPage.Saved) } }
                        songs(lib.saved.take(SECTION_ROWS), "saved")
                    }
                    if (lib.recent.isNotEmpty()) {
                        item("recent") { SongsHeader("Recently played", action = if (lib.recent.size > SECTION_ROWS) "See all" else null) { onPage(AddPage.Recent) } }
                        played(lib.recent.take(SECTION_ROWS), "recent", friends = false)
                    }
                    val friends = lib.fromFriends
                    if (friends.isNotEmpty()) {
                        item("friends") { SongsHeader("From your Jams with friends", action = if (friends.size > SECTION_ROWS) "See all" else null) { onPage(AddPage.Friends) } }
                        played(friends.take(SECTION_ROWS), "friends", friends = true)
                    }
                }
                is AddPage.OpenPlaylist -> {
                    val p = lib.playlist(page.id)
                    if (p == null) {
                        item("gone") { SongsEmpty("That playlist is gone.") }
                    } else {
                        item("actions") {
                            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (data.canControl) {
                                    PillButton("Play all", { actions.add(p.songs.inputs(), true) }, Modifier.weight(1f).testTag("jam-playlist-play"), style = ButtonStyle.Accent, small = true, enabled = p.songs.isNotEmpty())
                                }
                                PillButton("Shuffle", { actions.add(p.songs.shuffled().inputs(), data.canControl) }, Modifier.weight(1f), style = ButtonStyle.Outline, small = true, enabled = p.songs.size > 1, leading = HopIcons.Shuffle)
                                PillButton("Add all", { actions.add(p.songs.inputs(), false) }, Modifier.weight(1f).testTag("jam-playlist-add-all"), style = ButtonStyle.Outline, small = true, enabled = p.songs.isNotEmpty())
                            }
                        }
                        item("count") { Text(songCount(p.songs.size), style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.padding(vertical = 4.dp)) }
                        songs(p.songs, "pl")
                    }
                }
                AddPage.Saved -> if (lib.saved.isEmpty()) item("empty") { SongsEmpty("Nothing saved yet. Long-press a song to save it.") } else songs(lib.saved, "saved")
                AddPage.Recent -> played(lib.recent, "recent", friends = false)
                AddPage.Friends -> played(lib.fromFriends, "friends", friends = true)
                AddPage.Library -> {
                    item("import") { importRow() }
                    item("pl-head") { SongsHeader("Playlists") }
                    if (lib.playlists.isEmpty()) item("pl-empty") { SongsEmpty("No playlists yet.") }
                    items(lib.playlists, key = { "lib-${it.id}" }) { p -> PlaylistRow(p, { onPage(AddPage.OpenPlaylist(p.id)) }) }
                    item("saved-head") { SongsHeader("Saved songs", action = if (lib.saved.isNotEmpty()) "See all" else null) { onPage(AddPage.Saved) } }
                    if (lib.saved.isEmpty()) item("saved-empty") { SongsEmpty("Nothing saved yet. Long-press a song to save it.") }
                    songs(lib.saved.take(SECTION_ROWS), "lib-saved")
                    if (lib.recent.isNotEmpty()) {
                        item("recent-head") { SongsHeader("Recently played", action = "See all") { onPage(AddPage.Recent) } }
                        played(lib.recent.take(SECTION_ROWS), "lib-recent", friends = false)
                    }
                }
            }
        }
    }
    // Picking several: what to do with them.
    if (selection != null) {
        val picked = selection.mapNotNull { known[it] }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().testTag("jam-home-selection"), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PillButton("Cancel", { onSelection(null) }, style = ButtonStyle.Quiet, small = true)
            Spacer(Modifier.weight(1f))
            if (data.canControl) {
                PillButton("Play next", { actions.add(picked.inputs(), true); onSelection(null) }, style = ButtonStyle.Outline, small = true, enabled = picked.isNotEmpty())
            }
            PillButton(
                if (picked.isEmpty()) "Add" else "Add ${picked.size}",
                { actions.add(picked.inputs(), false); onSelection(null) },
                style = ButtonStyle.Accent,
                small = true,
                enabled = picked.isNotEmpty(),
                modifier = Modifier.testTag("jam-home-add-selected"),
            )
        }
    }
}
