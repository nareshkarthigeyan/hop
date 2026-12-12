package social.hop.ui.jam

import social.hop.platform.DeviceWords
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import social.hop.data.model.Jam
import social.hop.jam.MusicLibrary
import social.hop.jam.MusicLibraryState
import social.hop.jam.PlayedSong
import social.hop.jam.Playlist
import social.hop.jam.PlaylistCards
import social.hop.jam.Song
import social.hop.jam.songCount
import social.hop.ui.LocalNavigator
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.EmptyState
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopMenu
import social.hop.ui.components.HopMenuItem
import social.hop.ui.components.HopSheet
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.messages.ChatTarget
import social.hop.ui.messages.ChatTargetRow
import social.hop.ui.messages.chatTargets
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics

/** #125: the music library's pages (Profile → Music). */
object MusicRoutes {
    const val LIBRARY = "music"
    const val PLAYLIST = "music/playlist/{id}"
    fun playlist(id: String) = "music/playlist/${social.hop.platform.Uri.encode(id)}"
    const val SEND = "music/send/{id}"
    fun send(id: String) = "music/send/${social.hop.platform.Uri.encode(id)}"
}

/** The library page's tabs. */
internal enum class MusicTab(val label: String) { Saved("Saved"), Playlists("Playlists"), Recent("Recently played") }

/** What a song in the library does, whether a Jam is on or not. */
internal class LibrarySongActions(
    val inJam: Boolean,
    val addToJam: (List<Song>) -> Unit = {},
    val startJam: (String, List<Song>) -> Unit = { _, _ -> },
    val toggleSave: (Song) -> Unit = {},
    val addToPlaylist: (List<Song>) -> Unit = {},
)

/** Profile → Music: Saved, Playlists (and Import from link), Recently played. */
@Composable
fun MusicLibraryScreen() {
    val container = LocalAppContainer.current
    val nav = LocalNavigator.current
    val lib by container.music.state.collectAsStateWithLifecycle()
    val jam by container.jam.jam.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(MusicTab.Saved) }
    var toPlaylist by remember { mutableStateOf<List<Song>?>(null) }
    var creating by remember { mutableStateOf(false) }
    toPlaylist?.let { songs -> AddToPlaylistSheet(songs) { toPlaylist = null } }
    if (creating) {
        NameSheet("New playlist", "", "Make", onDismiss = { creating = false }) { name ->
            container.music.createPlaylist(name)?.let { nav.go(MusicRoutes.playlist(it.id)) }
            creating = false
        }
    }
    MusicLibraryContent(
        lib,
        tab,
        { tab = it },
        librarySongActions(container, jam) { toPlaylist = it },
        onBack = nav::back,
        onOpen = { nav.go(MusicRoutes.playlist(it.id)) },
        onNew = { creating = true },
        importRow = { ImportFromLink { p -> nav.go(MusicRoutes.playlist(p.id)) } },
        onClearRecent = { container.music.clearRecent() },
    )
}

internal fun librarySongActions(container: social.hop.AppContainer, jam: Jam?, onAddToPlaylist: (List<Song>) -> Unit) = LibrarySongActions(
    inJam = jam != null,
    addToJam = { songs -> container.jam.add(songs.inputs()); if (songs.size == 1) container.toast("Added to the Jam") },
    startJam = { title, songs -> container.jam.startPersonal(title, friendsCanJoin = true, tracks = songs.inputs()) },
    toggleSave = { song -> container.toast(if (container.music.toggleSave(song)) "Saved" else "Removed from Saved") },
    addToPlaylist = onAddToPlaylist,
)

@Composable
internal fun MusicLibraryContent(
    lib: MusicLibraryState,
    tab: MusicTab,
    onTab: (MusicTab) -> Unit,
    actions: LibrarySongActions,
    onBack: () -> Unit = {},
    onOpen: (Playlist) -> Unit = {},
    onNew: () -> Unit = {},
    importRow: @Composable () -> Unit = {},
    onClearRecent: () -> Unit = {},
) {
    val c = HopTheme.colors
    Column(Modifier.fillMaxSize().background(c.background).testTag("music-library")) {
        HopTopBar("Jam library", onBack = onBack, showDivider = false)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Space.page, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (t in MusicTab.entries) {
                val on = t == tab
                Text(
                    t.label,
                    style = HopTheme.type.label,
                    color = if (on) c.background else c.text,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (on) c.text else c.raised)
                        .clickable { onTab(t) }
                        .semantics { selected = on }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                        .testTag("music-tab-${t.name.lowercase()}"),
                )
            }
        }
        Hairline()
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Space.page, end = 8.dp, bottom = 24.dp)) {
            when (tab) {
                MusicTab.Saved -> {
                    if (lib.saved.isEmpty()) {
                        item("empty") { LibraryEmpty("Nothing saved yet", "Tap the bookmark on what's playing in a Jam, or long-press any video and pick Save.") }
                    } else {
                        item("count") { SongsHeader(songCount(lib.saved.size)) }
                        itemsIndexed(lib.saved, key = { i, s -> "s-$i-${s.videoId}" }) { _, s -> LibrarySong(s, lib, actions) }
                    }
                }
                MusicTab.Playlists -> {
                    item("import") { Box(Modifier.padding(top = 12.dp, end = 8.dp)) { importRow() } }
                    item("head") { SongsHeader("Your playlists", action = "New playlist", onAction = onNew) }
                    if (lib.playlists.isEmpty()) {
                        item("empty") { SongsEmpty("No playlists yet. Make one, import one, or add videos from any video's menu.") }
                    }
                    items(lib.playlists, key = { it.id }) { p ->
                        PlaylistRow(p, { onOpen(p) }, Modifier.testTag("music-playlist")) {
                            Icon(HopIcons.Chevron, null, Modifier.padding(end = 8.dp).size(18.dp), tint = c.tertiary)
                        }
                    }
                }
                MusicTab.Recent -> {
                    if (lib.recent.isEmpty()) {
                        item("empty") { LibraryEmpty("Nothing played yet", "What your Jams play shows up here, the last ${MusicLibrary.MAX_RECENT}.") }
                    } else {
                        item("head") { SongsHeader(songCount(lib.recent.size), action = "Clear", onAction = onClearRecent) }
                        itemsIndexed(lib.recent, key = { i, p -> "r-$i-${p.song.videoId}" }) { _, p -> LibrarySong(p.song, lib, actions, playedBy(p)) }
                    }
                }
            }
        }
    }
}

private fun playedBy(p: PlayedSong): String = listOfNotNull(
    p.by.takeIf { !p.byMe && it.isNotBlank() }?.let { "Added by $it" },
    songLine(p.song.artist, p.song.durationMs),
).joinToString(" · ")

@Composable
private fun LibraryEmpty(title: String, body: String) {
    val c = HopTheme.colors
    Column(Modifier.fillMaxWidth().padding(top = 40.dp, end = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(HopIcons.Note, null, Modifier.size(36.dp), tint = c.tertiary)
        Spacer(Modifier.height(12.dp))
        Text(title, style = HopTheme.type.headline, color = c.text)
        Spacer(Modifier.height(4.dp))
        Text(body, style = HopTheme.type.callout, color = c.secondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

/** A song in the library: a tap or long press opens what can be done with it. */
@Composable
internal fun LibrarySong(
    song: Song,
    lib: MusicLibraryState,
    actions: LibrarySongActions,
    subtitle: String = songLine(song.artist, song.durationMs),
    extra: (@Composable (close: () -> Unit) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    SongRow(
        song,
        modifier.testTag("music-song"),
        subtitle = subtitle,
        menu = { close ->
            if (actions.inJam) {
                HopMenuItem("Add to the Jam", HopIcons.Queue) { close(); actions.addToJam(listOf(song)) }
            } else {
                HopMenuItem("Play in a Jam", HopIcons.Jam) { close(); actions.startJam(song.title, listOf(song)) }
            }
            SongMenuItems(song, song.videoId in lib.savedIds, close, { actions.toggleSave(song) }, { actions.addToPlaylist(listOf(song)) })
            extra?.invoke(close)
        },
        trailing = { Icon(HopIcons.More, null, Modifier.padding(end = 8.dp).size(18.dp), tint = HopTheme.colors.tertiary) },
    )
}

/** A sheet with one name field: making or renaming a playlist. */
@Composable
internal fun NameSheet(title: String, initial: String, action: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val c = HopTheme.colors
    var name by rememberSaveable { mutableStateOf(initial) }
    HopSheet(onDismiss, tag = "music-name-sheet") {
        Text(title, style = HopTheme.type.title, color = c.text)
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 12.dp)) {
            if (name.isEmpty()) Text("Name", style = HopTheme.type.body, color = c.tertiary)
            BasicTextField(
                name,
                { name = it.take(MusicLibrary.NAME_MAX).replace('\n', ' ') },
                Modifier.fillMaxWidth().testTag("music-name-field"),
                textStyle = HopTheme.type.body.copy(color = c.text),
                cursorBrush = SolidColor(c.accent),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (name.isNotBlank()) onDone(name) }),
            )
        }
        Spacer(Modifier.height(16.dp))
        PillButton(action, { onDone(name) }, Modifier.fillMaxWidth().testTag("music-name-go"), style = ButtonStyle.Accent, enabled = name.isNotBlank())
    }
}

// ---- A playlist ------------------------------------------------------------------------------

/** One playlist: Play (in a Jam), Shuffle, its songs (drag to reorder), and its menu. */
@Composable
fun PlaylistScreen(id: String) {
    val container = LocalAppContainer.current
    val nav = LocalNavigator.current
    val lib by container.music.state.collectAsStateWithLifecycle()
    val jam by container.jam.jam.collectAsStateWithLifecycle()
    val p = lib.playlist(id)
    var toPlaylist by remember { mutableStateOf<List<Song>?>(null) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    toPlaylist?.let { songs -> AddToPlaylistSheet(songs) { toPlaylist = null } }
    if (p == null) {
        Column(Modifier.fillMaxSize().background(HopTheme.colors.background)) {
            HopTopBar("Playlist", onBack = nav::back)
            EmptyState("That playlist is gone", "It was removed on ${DeviceWords.thisDevice}.")
        }
        return
    }
    if (renaming) NameSheet("Rename playlist", p.name, "Rename", { renaming = false }) { container.music.rename(p.id, it); renaming = false }
    if (deleting) {
        HopSheet({ deleting = false }, tag = "music-delete-sheet") {
            Text("Remove “${p.name}”?", style = HopTheme.type.title, color = HopTheme.colors.text)
            Spacer(Modifier.height(6.dp))
            Text("Its ${songCount(p.songs.size)} stay wherever else you saved them. This can't be undone.", style = HopTheme.type.callout, color = HopTheme.colors.secondary)
            Spacer(Modifier.height(16.dp))
            PillButton("Remove playlist", { container.music.deletePlaylist(p.id); deleting = false; nav.back() }, Modifier.fillMaxWidth().testTag("music-delete-go"), style = ButtonStyle.Accent)
            Spacer(Modifier.height(8.dp))
            PillButton("Keep it", { deleting = false }, Modifier.fillMaxWidth(), style = ButtonStyle.Outline)
        }
    }
    PlaylistContent(
        p,
        lib,
        librarySongActions(container, jam) { toPlaylist = it },
        onBack = nav::back,
        onRename = { renaming = true },
        onSend = { nav.go(MusicRoutes.send(p.id)) },
        onDelete = { deleting = true },
        onMove = { from, to -> container.music.move(p.id, from, to) },
        onRemove = { i -> container.music.removeFromPlaylist(p.id, i) },
        onPlayed = { if (jam == null) nav.back() },
    )
}

@Composable
internal fun PlaylistContent(
    p: Playlist,
    lib: MusicLibraryState,
    actions: LibrarySongActions,
    onBack: () -> Unit = {},
    onRename: () -> Unit = {},
    onSend: () -> Unit = {},
    onDelete: () -> Unit = {},
    onMove: (from: Int, to: Int) -> Unit = { _, _ -> },
    onRemove: (Int) -> Unit = {},
    onPlayed: () -> Unit = {},
) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    var menu by remember { mutableStateOf(false) }
    var rowPx by remember { mutableFloatStateOf(1f) }
    val rowGuess = with(LocalDensity.current) { 60.dp.toPx() }
    if (rowPx <= 1f) rowPx = rowGuess
    var dragIndex by remember { mutableStateOf<Int?>(null) }
    var dragDy by remember { mutableFloatStateOf(0f) }
    val target = dragIndex?.let { (it + Math.round(dragDy / rowPx)).coerceIn(0, p.songs.size - 1) } ?: -1
    Column(Modifier.fillMaxSize().background(c.background).testTag("music-playlist-page")) {
        HopTopBar(
            null,
            onBack = onBack,
            showDivider = false,
            actions = {
                Box {
                    HopIconButton(HopIcons.More, "More", { menu = true }, modifier = Modifier.testTag("music-playlist-more"))
                    HopMenu(menu, { menu = false }) {
                        HopMenuItem("Send in a chat", HopIcons.Send) { menu = false; onSend() }
                        HopMenuItem("Rename", HopIcons.Pen) { menu = false; onRename() }
                        HopMenuItem("Remove playlist", HopIcons.Trash, destructive = true) { menu = false; onDelete() }
                    }
                }
            },
        )
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item("head") {
                Column(Modifier.fillMaxWidth().padding(horizontal = Space.page)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PlaylistCover(p.songs, 104.dp, corner = 14.dp)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = HopTheme.type.title, color = c.text, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("music-playlist-name"))
                            Spacer(Modifier.height(2.dp))
                            Text(
                                listOfNotNull(songCount(p.songs.size), "from YouTube".takeIf { p.source != null }).joinToString(" · "),
                                style = HopTheme.type.caption,
                                color = c.secondary,
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val play = {
                            if (actions.inJam) actions.addToJam(p.songs) else actions.startJam(p.name, p.songs)
                            onPlayed()
                        }
                        val shuffle = {
                            val s = p.songs.shuffled()
                            if (actions.inJam) actions.addToJam(s) else actions.startJam(p.name, s)
                            onPlayed()
                        }
                        PillButton(
                            if (actions.inJam) "Add" else "Play",
                            play,
                            Modifier.weight(1f).testTag("music-playlist-play"),
                            style = ButtonStyle.Accent,
                            enabled = p.songs.isNotEmpty(),
                            leading = if (actions.inJam) HopIcons.Plus else HopIcons.Play,
                        )
                        PillButton("Shuffle", shuffle, Modifier.weight(1f).testTag("music-playlist-shuffle"), style = ButtonStyle.Outline, enabled = p.songs.size > 1, leading = HopIcons.Shuffle)
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            if (p.songs.isEmpty()) {
                item("empty") { SongsEmpty("Nothing here yet. Long-press any video in a Jam and pick Add to playlist.", Modifier.padding(horizontal = Space.page)) }
            }
            itemsIndexed(p.songs, key = { i, s -> "$i-${s.videoId}" }) { i, s ->
                val shift = when {
                    dragIndex == null || i == dragIndex -> 0f
                    i in (dragIndex!! + 1)..target -> -rowPx
                    i in target until dragIndex!! -> rowPx
                    else -> 0f
                }
                val animated by animateFloatAsState(shift, if (HopTheme.reducedMotion) tween(0) else tween(160), label = "shift")
                Row(
                    Modifier
                        .onSizeChanged { if (it.height > 0) rowPx = it.height.toFloat() }
                        .zIndex(if (i == dragIndex) 1f else 0f)
                        .graphicsLayer { translationY = if (i == dragIndex) dragDy else animated }
                        .background(if (i == dragIndex) c.raised else c.background)
                        .padding(start = Space.page),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) {
                        LibrarySong(s, lib, actions, extra = { close ->
                            HopMenuItem("Remove from this playlist", HopIcons.Trash, destructive = true) { close(); onRemove(i) }
                        })
                    }
                    Box(
                        Modifier
                            .size(44.dp)
                            .pointerInput(p.id, p.songs.size) {
                                detectDragGestures(
                                    onDragStart = { haptics.longPress(); dragIndex = i; dragDy = 0f },
                                    onDragEnd = {
                                        val from = dragIndex
                                        if (from != null) {
                                            val to = (from + Math.round(dragDy / rowPx)).coerceIn(0, p.songs.size - 1)
                                            if (to != from) onMove(from, to)
                                        }
                                        dragIndex = null
                                        dragDy = 0f
                                    },
                                    onDragCancel = { dragIndex = null; dragDy = 0f },
                                ) { change, d ->
                                    change.consume()
                                    dragDy += d.y
                                }
                            }
                            .testTag("music-drag"),
                        contentAlignment = Alignment.Center,
                    ) { Icon(HopIcons.Grip, "Drag to reorder", Modifier.size(20.dp), tint = c.tertiary) }
                }
            }
        }
    }
}

// ---- Send a playlist into a chat -------------------------------------------------------------

/** "Send in a chat": the chats I can send to; a tap sends the playlist as a card. */
@Composable
fun SendPlaylistScreen(id: String) {
    val container = LocalAppContainer.current
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val lib by container.music.state.collectAsStateWithLifecycle()
    val p = lib.playlist(id)
    var targets by remember { mutableStateOf<List<ChatTarget>?>(null) }
    var sending by remember { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) { targets = chatTargets(container) }
    Column(Modifier.fillMaxSize().background(c.background).testTag("music-send")) {
        HopTopBar("Send in a chat", onBack = nav::back)
        if (p != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                PlaylistCover(p.songs, 44.dp)
                Spacer(Modifier.width(12.dp))
                Text(p.summary, style = HopTheme.type.label, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Hairline()
        }
        val t = targets
        when {
            p == null -> EmptyState("That playlist is gone", "It was removed on ${DeviceWords.thisDevice}.")
            t == null -> CenteredLoader()
            t.isEmpty() -> EmptyState("No chats yet", "Add a friend or start a group first.")
            else -> LazyColumn(Modifier.fillMaxSize().navigationBarsPadding()) {
                items(t, key = { it.chat }) { target ->
                    ChatTargetRow(target, enabled = sending == null, tag = "music-send-${target.title}", onClick = {
                        haptics.send()
                        sending = target.chat
                        scope.launch {
                            runCatching {
                                val me = social.hop.ui.messages.ChatApps.myName(container)
                                social.hop.ui.messages.ChatApps.start(container, target.chat, PlaylistCards.KIND, PlaylistCards.fallback(me, p), PlaylistCards.card(p))
                            }.onSuccess {
                                container.toast("Sent to ${target.title}")
                                nav.back()
                            }.onFailure { container.toast(it.friendly()) }
                            sending = null
                        }
                    }) {
                        if (sending == target.chat) social.hop.ui.components.ThinSpinner(16.dp, c.secondary)
                    }
                }
            }
        }
    }
}
