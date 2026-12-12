package social.hop.ui.profile

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import social.hop.data.model.Limits
import social.hop.data.model.PhotoAlbum
import social.hop.data.model.Post
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.components.ImageTile
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** A clean album name, or null if [raw] isn't one: trimmed, one line, at most [Limits.ALBUM_NAME_MAX] characters. */
fun cleanAlbumName(raw: String): String? =
    raw.replace(UNNAMED_MARK.toString(), "").trim().takeIf { it.isNotEmpty() && it.length <= Limits.ALBUM_NAME_MAX && '\n' !in it }

/**
 * Album names are optional. An album is still identified by a name on the wire (a photo's label; empty means no
 * album), so an album without one gets a numbered internal name: an invisible mark, then "Album 1", "Album 2"… Hop
 * shows no name for it anywhere; an older app, which doesn't know the mark, shows "Album 1".
 */
private const val UNNAMED_MARK = '\u2063' // INVISIBLE SEPARATOR: kept by trimming, allowed in album labels
private const val UNNAMED_PREFIX = "${UNNAMED_MARK}Album "

/** Whether [name] is the internal name of an album without a name. */
fun isUnnamedAlbum(name: String?): Boolean = name != null && name.startsWith(UNNAMED_PREFIX)

/** The name to show for album [name]: null for none (no album, or an album without a name). */
fun albumTitle(name: String?): String? = name?.takeUnless { isUnnamedAlbum(it) }

/** The internal name for a new album without a name: the next number after those in [existing]. */
fun nextUnnamedAlbum(existing: List<String>): String {
    val used = existing.mapNotNull { n -> if (isUnnamedAlbum(n)) n.removePrefix(UNNAMED_PREFIX).toIntOrNull() else null }
    return UNNAMED_PREFIX + ((used.maxOrNull() ?: 0) + 1)
}

/**
 * The page a horizontal drag of [dx] px lands on, from page [index] of [pages]: a drag left (negative) goes to the
 * next page, right to the previous one, and a short drag or an edge stays put.
 */
fun swipeTarget(index: Int, dx: Float, threshold: Float, pages: Int): Int {
    val to = when {
        dx < -threshold -> index + 1
        dx > threshold -> index - 1
        else -> index
    }
    return if (to in 0 until pages) to else index
}

/** Which media page (null = All) a profile shows after its albums are read. Pure, unit-tested. */
object AlbumChoice {
    /**
     * [current] is the page shown; [albums] the album names just read (null if the read failed: then nothing is
     * dropped); [default] the owner's default album, if it exists; [applied] the default this screen switched to
     * by itself. With [followDefault] (a visitor who hasn't picked a page) the page follows the owner's default
     * whenever it becomes known or changes. An album that no longer exists falls back to All.
     */
    fun next(current: String?, albums: List<String>?, default: String?, applied: String?, followDefault: Boolean): String? {
        if (followDefault && current == applied && default != current) return default
        if (current != null && albums != null && current !in albums) return null
        return current
    }
}

/** Whether my own grid layout must be published: what others see now ([published] code, null = never) differs. */
object GridSync {
    /** Only the grid part of the code counts ([ProfileLayout]); a grid code from a newer app is left alone. */
    fun needsPublish(published: Int?, mine: social.hop.data.PhotoGridStyle): Boolean {
        val grid = published?.and(ProfileLayout.STYLE_MASK)
        return social.hop.data.PhotoGridStyle.fromCode(grid) != mine && (grid == null || social.hop.data.PhotoGridStyle.entries.any { it.code == grid })
    }
}

/**
 * Above the grid when someone has albums: dots for the pages (All, then each album) with the current one filled,
 * and the album's name when on an album. On "All" there is no title.
 */
@Composable
fun AlbumPageHeader(pages: Int, index: Int, title: String?) {
    val c = HopTheme.colors
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Space.page).padding(top = Space.m, bottom = Space.m).testTag("album-page-header"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val shown = albumTitle(title)
        if (shown != null) {
            Text(shown, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.testTag("album-title"))
            Spacer(Modifier.height(Space.s))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (i in 0 until pages) {
                Box(Modifier.size(6.dp).background(if (i == index) c.text else c.hairline, CircleShape))
            }
        }
    }
}

/** Asks for an album name (new, or a rename). The name is optional: [onConfirm] gets null for none. */
@Composable
fun AlbumNameDialog(title: String, initial: String?, confirm: String, onDismiss: () -> Unit, onConfirm: (String?) -> Unit) {
    val c = HopTheme.colors
    // An album without a name starts with an empty field, never its internal "Album 1".
    var name by remember { mutableStateOf(albumTitle(initial).orEmpty()) }
    val clean = cleanAlbumName(name)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text(title, style = HopTheme.type.title, color = c.text) },
        text = {
            Column {
                Box(Modifier.fillMaxWidth().background(c.raised, androidx.compose.foundation.shape.RoundedCornerShape(10.dp)).padding(12.dp)) {

                    BasicTextField(
                        name, { name = it.replace("\n", "").take(Limits.ALBUM_NAME_MAX) },
                        singleLine = true,
                        textStyle = HopTheme.type.body.copy(color = c.text),
                        cursorBrush = SolidColor(c.accent),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth().testTag("album-name-field"),
                    )
                }
                Text(
                    "${name.length}/${Limits.ALBUM_NAME_MAX}. A name is optional. Everyone who opens your profile sees it.",
                    style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(clean) }) {
                Text(confirm, color = c.text, style = HopTheme.type.label, modifier = Modifier.testTag("album-name-ok"))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = c.text, style = HopTheme.type.label) } },
    )
}

/** Pick which of my photos go into a new album. */
@Composable
fun AlbumPhotoChooser(name: String, photos: List<Post>?, onDismiss: () -> Unit, onDone: (List<Post>) -> Unit) {
    val c = HopTheme.colors
    var chosen by remember { mutableStateOf(setOf<String>()) }
    HopSheet(onDismiss, tag = "album-chooser") {
        Text(albumTitle(name)?.let { "Add to “$it”" } ?: "Add to the album", style = HopTheme.type.title, color = c.text)
        Spacer(Modifier.height(Space.m))
        when {
            photos == null -> Text("Loading your media…", style = HopTheme.type.callout, color = c.secondary)
            photos.isEmpty() -> Text("You haven't shared any media yet. Share some, then add it to an album.", style = HopTheme.type.callout, color = c.secondary)
            else -> Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                photos.chunked(4).forEach { row ->
                    Row(Modifier.fillMaxWidth().padding(bottom = 2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        for (i in 0 until 4) {
                            val post = row.getOrNull(i)
                            if (post == null) Spacer(Modifier.weight(1f)) else ChoosableTile(post, post.id in chosen, Modifier.weight(1f)) {
                                chosen = if (post.id in chosen) chosen - post.id else chosen + post.id
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(Space.m))
        PillButton(
            if (chosen.isEmpty()) "Create album" else "Create with ${chosen.size}", { onDone(photos.orEmpty().filter { it.id in chosen }) },
            style = ButtonStyle.Accent, modifier = Modifier.fillMaxWidth().testTag("album-create"),
        )
        Spacer(Modifier.height(Space.l))
    }
}

@Composable
private fun ChoosableTile(post: Post, selected: Boolean, modifier: Modifier, onToggle: () -> Unit) {
    val first = post.images.firstOrNull() ?: return
    Box(modifier.aspectRatio(1f)) {
        ImageTile(first, Modifier.matchParentSize(), 0, protect = true) { onToggle() }
        Box(Modifier.matchParentSize().clickable(onClick = onToggle).testTag("choose-${post.id}"))
        Box(
            Modifier
                .align(Alignment.TopEnd).padding(6.dp).size(22.dp)
                .background(if (selected) HopTheme.colors.accent else HopTheme.colors.mediaScrim.copy(alpha = 0.4f), CircleShape)
                .then(if (selected) Modifier else Modifier.border(1.5.dp, HopTheme.colors.onStage, CircleShape)),
            contentAlignment = Alignment.Center,
        ) { if (selected) Icon(HopIcons.Check, null, Modifier.size(14.dp), tint = HopTheme.colors.onAccent) }
    }
}

/** Where one photo goes: an existing album, a new one, or none. */
@Composable
fun AlbumPickerSheet(post: Post, albums: List<PhotoAlbum>, onDismiss: () -> Unit, onPick: (String?) -> Unit, onNew: () -> Unit) {
    val c = HopTheme.colors
    HopSheet(onDismiss, tag = "album-picker") {
        Text("Album", style = HopTheme.type.title, color = c.text)
        Spacer(Modifier.height(Space.s))
        albums.forEach { a ->
            // An album without a name is told apart by what it holds.
            val label = albumTitle(a.name) ?: if (a.count == 1) "1 post" else "${a.count} posts"
            AlbumRow(label, if (post.album == a.name) "Here" else null, "pick-album-${a.name}") { onPick(a.name) }
            Hairline()
        }
        if (albums.size < Limits.ALBUMS_MAX) {
            AlbumRow("New album…", null, "pick-album-new", onNew)
            Hairline()
        }
        if (post.album != null) AlbumRow("Remove from album", null, "pick-album-none") { onPick(null) }
        Spacer(Modifier.height(Space.l))
    }
}

@Composable
private fun AlbumRow(text: String, note: String?, tag: String, onClick: () -> Unit) {
    val c = HopTheme.colors
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = HopTheme.type.body, color = c.text, modifier = Modifier.weight(1f))
        if (note != null) Text(note, style = HopTheme.type.caption, color = c.secondary)
    }
}
