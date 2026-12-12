package social.hop.ui.jam

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import social.hop.media.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import social.hop.data.model.JamTrackInput
import social.hop.jam.JamArt
import social.hop.jam.JamLinks
import social.hop.jam.JamResolveException
import social.hop.jam.JamResolver
import social.hop.jam.JamSource
import social.hop.jam.MusicLibrary
import social.hop.jam.Playlist
import social.hop.jam.Song
import social.hop.jam.songCount
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopMenu
import social.hop.ui.components.HopMenuItem
import social.hop.ui.components.HopSheet
import social.hop.ui.components.PillButton
import social.hop.ui.components.ThinSpinner
import social.hop.ui.theme.HopTheme
import social.hop.util.rememberHaptics

/*
 * #125: the pieces every song list shares (the add sheet, Up next's suggestions, the music
 * library, the playlist card): a song row, a playlist's cover, "Add to playlist" and the import.
 */

/** A list row's thumbnail (small, cached). */
@Composable
internal fun rememberSongArt(videoId: String): ImageBitmap? {
    val art by produceState(JamArt.cachedSmall(videoId)?.asImageBitmap(), videoId) {
        if (value == null) value = JamArt.loadSmall(videoId)?.asImageBitmap()
    }
    return art
}

@Composable
internal fun SongThumb(videoId: String, width: Dp, height: Dp, modifier: Modifier = Modifier, corner: Dp = 6.dp) {
    val c = HopTheme.colors
    Box(modifier.size(width, height).clip(RoundedCornerShape(corner)).background(c.raised)) {
        rememberSongArt(videoId)?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

/** "Artist · 3:45". */
internal fun songLine(artist: String, durationMs: Long): String =
    listOf(artist, if (durationMs > 0) jamClock(durationMs) else "").filter(String::isNotBlank).joinToString(" · ")

/**
 * One song: thumbnail, title, artist · length, and on the right ▶ (play next, with control) and
 * + (add). With [selected] set, the list is picking several: a tap ticks it. A long press opens
 * [menu] (Save, Add to playlist, Select...).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SongRow(
    song: Song,
    modifier: Modifier = Modifier,
    subtitle: String = songLine(song.artist, song.durationMs),
    suggested: Boolean = false,
    selected: Boolean? = null,
    added: Boolean = false,
    onTap: (() -> Unit)? = null,
    onPlayNext: (() -> Unit)? = null,
    onAdd: (() -> Unit)? = null,
    menu: (@Composable (close: () -> Unit) -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (open || selected == true) c.raised else androidx.compose.ui.graphics.Color.Transparent)
                .combinedClickable(
                    enabled = onTap != null || menu != null || selected != null,
                    onClick = { onTap?.invoke() ?: run { if (menu != null) open = true } },
                    onLongClick = if (menu != null) ({ haptics.longPress(); open = true }) else null,
                )
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SongThumb(song.videoId, 64.dp, 36.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(song.title, style = HopTheme.type.label, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (suggested) {
                        Icon(HopIcons.Spark, null, Modifier.size(12.dp).testTag("jam-suggested-spark"), tint = c.accent)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(subtitle, style = HopTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            when {
                selected != null -> Box(Modifier.padding(horizontal = 10.dp).size(24.dp), contentAlignment = Alignment.Center) {
                    if (selected) {
                        Box(Modifier.size(22.dp).background(c.accent, CircleShape), contentAlignment = Alignment.Center) {
                            Icon(HopIcons.Check, "Selected", Modifier.size(14.dp), tint = c.onAccent)
                        }
                    } else {
                        Box(Modifier.size(22.dp).border(1.5.dp, c.tertiary, CircleShape).semantics { contentDescription = "Not selected" })
                    }
                }
                trailing != null -> trailing()
                else -> {
                    if (onPlayNext != null) HopIconButton(HopIcons.SkipNext, "Play next", onPlayNext, size = 20.dp, tint = c.secondary, modifier = Modifier.testTag("jam-song-next"))
                    if (onAdd != null) {
                        Box(
                            Modifier
                                .padding(start = 2.dp)
                                .size(36.dp)
                                .clip(CircleShape)
                                .clickable(enabled = !added, onClickLabel = "Add to the queue", onClick = onAdd)
                                .testTag("jam-song-add"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.size(30.dp).background(c.raised, CircleShape), contentAlignment = Alignment.Center) {
                                Icon(if (added) HopIcons.Check else HopIcons.Plus, if (added) "Added" else "Add", Modifier.size(17.dp), tint = if (added) c.secondary else c.text)
                            }
                        }
                    }
                }
            }
        }
        if (menu != null) HopMenu(open, { open = false }) { menu { open = false } }
    }
}

/** The usual long-press items for a song: Save (or take it out of Saved) and Add to playlist. */
@Composable
internal fun SongMenuItems(song: Song, saved: Boolean, close: () -> Unit, onSave: () -> Unit, onAddToPlaylist: () -> Unit) {
    HopMenuItem(if (saved) "Remove from Saved" else "Save", if (saved) HopIcons.BookmarkFilled else HopIcons.Bookmark) { close(); onSave() }
    HopMenuItem("Add to playlist", HopIcons.Plus) { close(); onAddToPlaylist() }
}

/** A playlist's cover: its first four thumbnails in a square (one fills it when that's all there is). */
@Composable
internal fun PlaylistCover(songs: List<Song>, size: Dp, modifier: Modifier = Modifier, corner: Dp = 10.dp) {
    val c = HopTheme.colors
    val ids = songs.map { it.videoId }.distinct().take(4)
    Box(modifier.size(size).clip(RoundedCornerShape(corner)).background(c.raised), contentAlignment = Alignment.Center) {
        when {
            ids.isEmpty() -> Icon(HopIcons.Note, null, Modifier.size(size / 2.5f), tint = c.tertiary)
            ids.size < 4 -> SongThumb(ids[0], size, size, corner = 0.dp)
            else -> Column {
                for (r in 0..1) Row {
                    for (k in 0..1) SongThumb(ids[r * 2 + k], size / 2, size / 2, corner = 0.dp)
                }
            }
        }
    }
}

/** A playlist in a row of them: cover, name, count. */
@Composable
internal fun PlaylistTile(p: Playlist, onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false, width: Dp = 112.dp) {
    val c = HopTheme.colors
    Column(
        modifier
            .width(width)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) c.accentSoft else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(onClickLabel = "Open ${p.name}", onClick = onClick)
            .padding(6.dp),
    ) {
        PlaylistCover(p.songs, width - 12.dp)
        Spacer(Modifier.height(6.dp))
        Text(p.name, style = HopTheme.type.label, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(songCount(p.songs.size), style = HopTheme.type.caption, color = c.secondary, maxLines = 1)
    }
}

/** A playlist in a list: cover, name, count, and [trailing]. */
@Composable
internal fun PlaylistRow(p: Playlist, onClick: () -> Unit, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    val c = HopTheme.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlaylistCover(p.songs, 52.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(p.name, style = HopTheme.type.label, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(songCount(p.songs.size), style = HopTheme.type.caption, color = c.secondary, maxLines = 1)
        }
        trailing()
    }
}

/** A section's heading, with an optional link on the right ("See all"). */
@Composable
internal fun SongsHeader(title: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
    val c = HopTheme.colors
    Row(modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (action != null) {
            Text(
                action,
                style = HopTheme.type.label,
                color = c.accentText,
                maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onAction).padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
    }
}

/**
 * "Add to playlist": my playlists, a tap adds [songs] to one; or a new one by name. Says how it
 * went in a toast.
 */
@Composable
internal fun AddToPlaylistSheet(songs: List<Song>, onDismiss: () -> Unit) {
    val container = LocalAppContainer.current
    val lib by container.music.state.collectAsStateWithLifecycle()
    HopSheet(onDismiss, tag = "jam-add-to-playlist") {
        AddToPlaylistContent(
            songs,
            lib.playlists,
            onPick = { p ->
                val n = container.music.addToPlaylist(p.id, songs)
                container.toast(if (n == 0) "Already in “${p.name}”" else "Added to “${p.name}”")
                onDismiss()
            },
            onNew = { name ->
                val p = container.music.createPlaylist(name, songs)
                container.toast(if (p == null) "You have ${MusicLibrary.MAX_PLAYLISTS} playlists. Remove one first." else "Made “${p.name}”")
                onDismiss()
            },
        )
    }
}

@Composable
internal fun AddToPlaylistContent(songs: List<Song>, playlists: List<Playlist>, onPick: (Playlist) -> Unit, onNew: (String) -> Unit) {
    val c = HopTheme.colors
    var name by rememberSaveable { mutableStateOf("") }
    Text("Add to playlist", style = HopTheme.type.title, color = c.text)
    Text(if (songs.size == 1) songs[0].title else songCount(songs.size), style = HopTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Spacer(Modifier.height(12.dp))
    Row(
        Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(14.dp)).padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
            if (name.isEmpty()) Text("New playlist", style = HopTheme.type.body, color = c.tertiary, maxLines = 1)
            BasicTextField(
                name,
                { name = it.take(MusicLibrary.NAME_MAX).replace('\n', ' ') },
                Modifier.fillMaxWidth().testTag("jam-new-playlist-name"),
                textStyle = HopTheme.type.body.copy(color = c.text),
                cursorBrush = SolidColor(c.accent),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (name.isNotBlank()) onNew(name) }),
            )
        }
        PillButton("Make", { onNew(name) }, small = true, style = ButtonStyle.Quiet, enabled = name.isNotBlank(), modifier = Modifier.testTag("jam-new-playlist-go"))
    }
    if (playlists.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
            items(playlists, key = { it.id }) { p -> PlaylistRow(p, { onPick(p) }, Modifier.testTag("jam-pick-playlist")) }
        }
    }
}

/** Where an import from a link stands. */
internal data class ImportState(val working: Boolean = false, val count: Int = 0, val error: String? = null)

/**
 * "Import from link": paste a YouTube or YouTube Music playlist link and every song in it becomes
 * a playlist here.
 */
@Composable
internal fun ImportFromLink(modifier: Modifier = Modifier, onDone: (Playlist) -> Unit = {}) {
    val container = LocalAppContainer.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val resolver = remember { JamResolver() }
    var text by rememberSaveable { mutableStateOf("") }
    var state by remember { mutableStateOf(ImportState()) }
    ImportFromLinkContent(
        text,
        { text = it.take(2_000); state = state.copy(error = null) },
        state,
        onPaste = { clipboard.getText()?.text?.let { text = it.take(2_000) } },
        onGo = go@{
            val source = JamLinks.parse(text) as? JamSource.YouTubePlaylist
            if (source == null) {
                state = ImportState(error = "Paste a link to a YouTube or YouTube Music playlist")
                return@go
            }
            state = ImportState(working = true)
            scope.launch {
                state = try {
                    val p = container.music.import(source, resolver) { n -> state = state.copy(count = n) }
                    container.toast("Imported “${p.name}” · ${songCount(p.songs.size)}")
                    text = ""
                    onDone(p)
                    ImportState()
                } catch (e: JamResolveException) {
                    ImportState(error = e.message)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ImportState(error = e.friendly())
                }
            }
        },
        modifier = modifier,
    )
}

@Composable
internal fun ImportFromLinkContent(
    text: String,
    onText: (String) -> Unit,
    state: ImportState,
    onPaste: () -> Unit = {},
    onGo: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val c = HopTheme.colors
    Column(modifier.fillMaxWidth().testTag("jam-import-link")) {
        Text("Import from link", style = HopTheme.type.headline, color = c.text)
        Text("A YouTube or YouTube Music playlist. Everything in it is added.", style = HopTheme.type.caption, color = c.secondary)
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(14.dp)).padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
                if (text.isEmpty()) Text("Paste a playlist link", style = HopTheme.type.body, color = c.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                BasicTextField(
                    text,
                    onText,
                    Modifier.fillMaxWidth().testTag("jam-import-field"),
                    textStyle = HopTheme.type.body.copy(color = c.text),
                    cursorBrush = SolidColor(c.accent),
                    singleLine = true,
                    enabled = !state.working,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { if (text.isNotBlank()) onGo() }),
                )
            }
            when {
                state.working -> Box(Modifier.padding(horizontal = 12.dp)) { ThinSpinner(16.dp, c.accent) }
                text.isEmpty() -> PillButton("Paste", onPaste, small = true, style = ButtonStyle.Quiet)
                else -> PillButton("Import", onGo, small = true, style = ButtonStyle.Quiet, modifier = Modifier.testTag("jam-import-go"))
            }
        }
        when {
            state.working -> Text(if (state.count > 0) "Importing · ${songCount(state.count)} so far" else "Looking it up…", style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.padding(top = 6.dp))
            state.error != null -> Text(state.error, style = HopTheme.type.caption, color = c.danger, modifier = Modifier.padding(top = 6.dp).testTag("jam-import-error"))
        }
    }
}

/** Songs as the queue takes them. */
internal fun List<Song>.inputs(): List<JamTrackInput> = map { it.toInput() }

/** A short line in place of a section that has nothing yet. */
@Composable
internal fun SongsEmpty(text: String, modifier: Modifier = Modifier) {
    Text(text, style = HopTheme.type.caption, color = HopTheme.colors.secondary, modifier = modifier.padding(vertical = 8.dp))
}

/** Rows of the same height while suggestions load. */
@Composable
internal fun SongsLoading(rows: Int = 3) {
    val c = HopTheme.colors
    Column(Modifier.testTag("jam-songs-loading")) {
        repeat(rows) { i ->
            Row(Modifier.fillMaxWidth().height(60.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(64.dp, 36.dp).clip(RoundedCornerShape(6.dp)).background(c.raised))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.fillMaxWidth(if (i == 1) 0.55f else 0.75f).height(11.dp).clip(CircleShape).background(c.raised))
                    Box(Modifier.fillMaxWidth(0.35f).height(9.dp).clip(CircleShape).background(c.raised))
                }
            }
        }
    }
}

/**
 * "Start with a playlist" in the Start a Jam sheets: my playlists in a row; a tap picks one (its
 * songs fill the queue as the Jam starts), a second tap unpicks it. Nothing shows without any.
 */
@Composable
internal fun StartWithPlaylist(playlists: List<Playlist>, picked: String?, onPick: (String?) -> Unit, modifier: Modifier = Modifier) {
    if (playlists.none { it.songs.isNotEmpty() }) return
    val c = HopTheme.colors
    Column(modifier.fillMaxWidth().testTag("jam-start-playlist")) {
        Text("Start with a playlist", style = HopTheme.type.label, color = c.secondary, modifier = Modifier.padding(bottom = 4.dp))
        androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            items(playlists.filter { it.songs.isNotEmpty() }, key = { it.id }) { p ->
                PlaylistTile(p, { onPick(if (picked == p.id) null else p.id) }, Modifier.semantics { this.selected = picked == p.id }, selected = picked == p.id, width = 96.dp)
            }
        }
    }
}

/** "24 videos" for a button (the same as [songCount]; kept apart so a button can shorten it). */
internal fun songCountShort(n: Int): String = songCount(n)

/** "3:45" or "1:02:03". */
internal fun jamClock(ms: Long): String {
    val t = (ms / 1000).coerceAtLeast(0)
    val h = t / 3600
    val mm = (t % 3600) / 60
    val s = t % 60
    return if (h > 0) "%d:%02d:%02d".format(h, mm, s) else "%d:%02d".format(mm, s)
}
