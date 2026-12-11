package social.hop.ui.profile

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.LinkProblem
import social.hop.data.LinkSite
import social.hop.data.LinkTarget
import social.hop.data.ProfileLink
import social.hop.data.ProfileLinks
import social.hop.ui.LocalNavigator
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.EmptyState
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

// ---- Site badges ---------------------------------------------------------------------------------------------------

/** How a site's badge looks: its brand colour and a mark (a glyph, or a short monogram). Bundled; nothing is fetched. */
private class SiteLook(val tint: Color, val glyph: ImageVector? = null, val mono: String? = null)

private object SiteGlyphs {
    private fun g(name: String, vararg paths: String, filled: Boolean = false) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            for (p in paths) {
                addPath(
                    androidx.compose.ui.graphics.vector.addPathNodes(p),
                    fill = if (filled) SolidColor(Color.Black) else null,
                    stroke = if (filled) null else SolidColor(Color.Black),
                    strokeLineWidth = 2f,
                    strokeLineCap = androidx.compose.ui.graphics.StrokeCap.Round,
                    strokeLineJoin = androidx.compose.ui.graphics.StrokeJoin.Round,
                )
            }
        }.build()

    val Play = g("site.play", "M9.5 7.5v9l7.5-4.5z", filled = true)
    val Camera = g("site.camera", "M7.5 5h9A2.5 2.5 0 0 1 19 7.5v9a2.5 2.5 0 0 1-2.5 2.5h-9A2.5 2.5 0 0 1 5 16.5v-9A2.5 2.5 0 0 1 7.5 5z", "M12 9a3 3 0 1 1 0 6a3 3 0 1 1 0-6z", "M16 8h.01")
    val Waves = g("site.waves", "M7 9.5c3.5-1.2 7.2-.9 10.2.8", "M7.6 12.6c2.9-.9 5.9-.6 8.4.7", "M8.2 15.4c2.2-.6 4.4-.4 6.3.5")
    val Note = g("site.note", "M10 16.5V7.5l7-1.5v9", "M8 14.5a2 2 0 1 1 0 4a2 2 0 1 1 0-4z", "M15 13a2 2 0 1 1 0 4a2 2 0 1 1 0-4z")
    val Cloud = g("site.cloud", "M8 17h8.5a3.5 3.5 0 0 0 .4-7 5 5 0 0 0-9.6 1.2A3 3 0 0 0 8 17z")
    val Book = g("site.book", "M6 5.5h8.5A2.5 2.5 0 0 1 17 8v10.5H8.5A2.5 2.5 0 0 1 6 16z", "M6 16a2.5 2.5 0 0 1 2.5-2.5H17")
    val Dots = g("site.dots", "M7.5 12h.01", "M12 12h.01", "M16.5 12h.01")
    val Mail = g("site.mail", "M5.5 7h13a1 1 0 0 1 1 1v8.5a1 1 0 0 1-1 1h-13a1 1 0 0 1-1-1V8a1 1 0 0 1 1-1z", "M5 7.8l7 5 7-5")
    val Rupee = g("site.rupee", "M8 6.5h8", "M8 10h8", "M10 6.5c2.8 0 4 1.3 4 3.2S12.8 13 10 13H8.5l5.5 5")
}

private fun lookOf(site: LinkSite): SiteLook = when (site) {
    LinkSite.GitHub -> SiteLook(Color(0xFF1F2328), mono = "GH")
    LinkSite.LinkedIn -> SiteLook(Color(0xFF0A66C2), mono = "in")
    LinkSite.YouTube -> SiteLook(Color(0xFFE62117), glyph = SiteGlyphs.Play)
    LinkSite.Instagram -> SiteLook(Color(0xFFD62976), glyph = SiteGlyphs.Camera)
    LinkSite.X -> SiteLook(Color(0xFF0F1419), mono = "X")
    LinkSite.Letterboxd -> SiteLook(Color(0xFF202830), glyph = SiteGlyphs.Dots)
    LinkSite.Spotify -> SiteLook(Color(0xFF1DB954), glyph = SiteGlyphs.Waves)
    LinkSite.AppleMusic -> SiteLook(Color(0xFFFA2D48), glyph = SiteGlyphs.Note)
    LinkSite.SoundCloud -> SiteLook(Color(0xFFFF5500), glyph = SiteGlyphs.Cloud)
    LinkSite.Behance -> SiteLook(Color(0xFF1769FF), mono = "Bē")
    LinkSite.Dribbble -> SiteLook(Color(0xFFEA4C89), mono = "Dr")
    LinkSite.Medium -> SiteLook(Color(0xFF242424), mono = "M")
    LinkSite.Substack -> SiteLook(Color(0xFFFF6719), mono = "S")
    LinkSite.Twitch -> SiteLook(Color(0xFF9146FF), mono = "Tw")
    LinkSite.Discord -> SiteLook(Color(0xFF5865F2), mono = "Dc")
    LinkSite.Reddit -> SiteLook(Color(0xFFFF4500), mono = "r/")
    LinkSite.Steam -> SiteLook(Color(0xFF1B2838), mono = "St")
    LinkSite.Strava -> SiteLook(Color(0xFFFC4C02), mono = "Sv")
    LinkSite.Goodreads -> SiteLook(Color(0xFF5A4636), glyph = SiteGlyphs.Book)
    LinkSite.Website -> SiteLook(Color.Unspecified, glyph = HopIcons.Link)
    LinkSite.Email -> SiteLook(Color.Unspecified, glyph = SiteGlyphs.Mail)
    LinkSite.Upi -> SiteLook(Color.Unspecified, glyph = SiteGlyphs.Rupee)
}

/** A site's round badge. Generic links (a website, email, UPI) sit quietly in the raised colour. */
@Composable
fun SiteBadge(site: LinkSite, size: Dp = 32.dp, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val look = lookOf(site)
    // Near-black brands would vanish on a dark background: they flip to ink there.
    val dark = look.tint != Color.Unspecified && look.tint.luminance() < 0.03f && c.isDark
    val bg = when {
        look.tint == Color.Unspecified -> c.raised
        dark -> c.text
        else -> look.tint
    }
    val fg = when {
        look.tint == Color.Unspecified -> c.text
        dark -> c.background
        else -> Color.White
    }
    Box(modifier.size(size).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
        if (look.glyph != null) {
            Icon(look.glyph, null, Modifier.size(size * 0.58f), tint = fg)
        } else {
            Text(
                look.mono.orEmpty(),
                color = fg,
                style = HopTheme.type.label.copy(fontWeight = FontWeight.Bold, fontSize = (size.value * 0.38f).sp, lineHeight = (size.value * 0.4f).sp),
                maxLines = 1,
            )
        }
    }
}

// ---- Opening a link ------------------------------------------------------------------------------------------------

/** Opens a profile link: web pages in Hop's browser (always https), mail and UPI in the phone's own apps. Never anything else. */
@Composable
fun rememberLinkOpener(): (ProfileLink) -> Unit {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val container = LocalAppContainer.current
    return remember(nav, context, container) {
        { link ->
            fun external(uri: String, none: String) {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addCategory(Intent.CATEGORY_BROWSABLE))
                } catch (_: ActivityNotFoundException) {
                    container.toast(none)
                }
            }
            when (val t = ProfileLinks.target(link.url)) {
                is LinkTarget.Browser -> nav.browser(t.url)
                is LinkTarget.Email -> external(t.uri, "No email app on this phone")
                is LinkTarget.Upi -> external(t.uri, "No UPI app on this phone")
                LinkTarget.Refused -> container.toast("Hop won't open this link")
            }
        }
    }
}

// ---- On a profile --------------------------------------------------------------------------------------------------

/** Under the bio: a row of link chips, and "Links" for the full list when there's more than fits. */
@Composable
fun ProfileLinkChips(links: List<ProfileLink>, onOpen: (ProfileLink) -> Unit, onAll: () -> Unit, modifier: Modifier = Modifier) {
    if (links.isEmpty()) return
    val c = HopTheme.colors
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("profile-links"),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        links.take(3).forEachIndexed { i, link ->
            val info = remember(link.url) { ProfileLinks.recognise(link.url) }
            Row(
                Modifier
                    .height(32.dp)
                    .clip(CircleShape)
                    .border(1.dp, c.hairline, CircleShape)
                    .clickable { onOpen(link) }
                    .padding(start = 4.dp, end = 12.dp)
                    .testTag("profile-link-$i"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SiteBadge(info.site, 24.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    chipLabel(link, info),
                    style = HopTheme.type.label,
                    color = c.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 160.dp),
                )
            }
        }
        if (links.size > 1) {
            Text(
                if (links.size > 3) "+${links.size - 3} more" else "Links",
                style = HopTheme.type.label,
                color = c.secondary,
                modifier = Modifier.clip(CircleShape).clickable(onClick = onAll).padding(horizontal = 8.dp, vertical = 6.dp).testTag("profile-links-all"),
            )
        }
    }
}

/** A chip says little: the custom title, or the handle on a known site ("naresh"), or the site / domain. */
internal fun chipLabel(link: ProfileLink, info: social.hop.data.LinkInfo = ProfileLinks.recognise(link.url)): String = when {
    link.title.isNotBlank() -> link.title
    info.site == LinkSite.Website || info.site == LinkSite.Email -> info.label
    else -> info.label.substringAfter(" · ", info.label)
}

/** Every link, with where it goes. */
@Composable
fun ProfileLinksSheet(name: String, links: List<ProfileLink>, onOpen: (ProfileLink) -> Unit, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    HopSheet(onDismiss, tag = "profile-links-sheet") {
        Text("$name's links", style = HopTheme.type.title, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(Space.s))
        Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
            links.forEachIndexed { i, link ->
                if (i > 0) Hairline(Modifier.padding(start = 44.dp))
                LinkLine(link, Modifier.clickable { onDismiss(); onOpen(link) }.padding(vertical = Space.m).testTag("links-sheet-$i")) {
                    Icon(HopIcons.External, null, Modifier.size(18.dp), tint = c.tertiary)
                }
            }
        }
        Text(
            "Web links open in Hop's browser.",
            style = HopTheme.type.caption, color = c.tertiary,
            modifier = Modifier.padding(top = Space.m),
        )
    }
}

/** A link as a row: badge, label, where it goes. */
@Composable
private fun LinkLine(link: ProfileLink, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    val c = HopTheme.colors
    val info = remember(link.url) { ProfileLinks.recognise(link.url) }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SiteBadge(info.site, 32.dp)
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(ProfileLinks.label(link), style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(info.destination, style = HopTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(Space.s))
        trailing()
    }
}

// ---- Editing (Edit profile → Links) --------------------------------------------------------------------------------

data class LinksEditState(
    val loading: Boolean = true,
    /** The list as published. */
    val saved: List<ProfileLink> = emptyList(),
    val links: List<ProfileLink> = emptyList(),
    val saving: Boolean = false,
    val done: Boolean = false,
) {
    val dirty: Boolean get() = !loading && links != saved
}

class LinksEditViewModel(private val container: AppContainer) : androidx.lifecycle.ViewModel() {
    private val backend get() = container.backend
    private val _state = MutableStateFlow(LinksEditState())
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val me = runCatching { backend.me() }.getOrNull()
            val links = me?.let { runCatching { backend.profileLinks(it.feed) }.getOrNull() }.orEmpty()
            _state.update { it.copy(loading = false, saved = links, links = links) }
        }
    }

    /**
     * Adds a link, or replaces the one at [index]. Returns what's wrong (for the dialog to show) or null when done.
     */
    fun put(raw: String, title: String, index: Int? = null): String? {
        val url = try {
            ProfileLinks.normalise(raw)
        } catch (e: LinkProblem) {
            return e.message
        }
        val link = ProfileLink(url, ProfileLinks.cleanTitle(title))
        val list = _state.value.links
        if (list.withIndex().any { (i, l) -> l.url == url && i != index }) return "That link is already there"
        if (index == null && list.size >= ProfileLinks.MAX) return "Up to ${ProfileLinks.MAX} links"
        _state.update { s -> s.copy(links = if (index == null) s.links + link else s.links.toMutableList().also { it[index] = link }) }
        return null
    }

    fun remove(index: Int) = _state.update { s -> s.copy(links = s.links.filterIndexed { i, _ -> i != index }) }

    fun move(from: Int, to: Int) = _state.update { s ->
        if (from !in s.links.indices || to !in s.links.indices || from == to) s
        else s.copy(links = s.links.toMutableList().also { it.add(to, it.removeAt(from)) })
    }

    fun save() {
        val s = _state.value
        if (!s.dirty) {
            _state.update { it.copy(done = true) }
            return
        }
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            runCatching { backend.setProfileLinks(s.links) }
                .onSuccess {
                    _state.update { it.copy(saving = false, saved = s.links, done = true) }
                    container.toast(if (s.links.isEmpty()) "Links removed from your profile" else "Links saved")
                }
                .onFailure { e ->
                    _state.update { it.copy(saving = false) }
                    container.toast(e.friendly())
                }
        }
    }
}

/** Edit profile → Links: add, title, reorder (drag the handle) and remove links. Saved together. */
@Composable
fun LinksEditScreen() {
    val vm = hopViewModel { LinksEditViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    var editing by remember { mutableStateOf<Int?>(null) }
    var adding by remember { mutableStateOf(false) }
    var discardAsk by remember { mutableStateOf(false) }
    LaunchedEffect(state.done) { if (state.done) nav.back() }
    BackHandler(enabled = state.dirty && !state.saving) { discardAsk = true }
    val back = { if (state.dirty && !state.saving) discardAsk = true else nav.back() }
    val full = state.links.size >= ProfileLinks.MAX

    Column(Modifier.fillMaxSize().background(c.background).testTag("links-screen")) {
        HopTopBar("Links", onBack = back, actions = {
            PillButton(
                "Save", vm::save, small = true, style = ButtonStyle.Ink,
                enabled = !state.saving && !state.loading,
                modifier = Modifier.padding(end = 8.dp).testTag("links-save"),
            )
        })
        when {
            state.loading -> CenteredLoader()
            state.links.isEmpty() -> EmptyState(
                title = "No links yet",
                body = "Add your GitHub, a playlist, your shop or a way to pay you. They show under your bio.",
                action = "Add a link",
                onAction = { adding = true },
            )
            else -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
                ReorderableLinks(state.links, onMove = vm::move, onTap = { editing = it })
                Hairline()
                Row(Modifier.padding(horizontal = Space.page, vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
                    if (!full) {
                        PillButton("Add a link", { adding = true }, style = ButtonStyle.Outline, small = true, leading = HopIcons.Plus, modifier = Modifier.testTag("links-add"))
                        Spacer(Modifier.width(Space.m))
                    }
                    Text(
                        "${state.links.size} of ${ProfileLinks.MAX}",
                        style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"), color = c.tertiary,
                    )
                }
                Text(
                    "Drag ≡ to reorder. The first three show under your bio, the rest under Links. Links are public, like your bio.",
                    style = HopTheme.type.caption, color = c.secondary,
                    modifier = Modifier.padding(horizontal = Space.page),
                )
                Spacer(Modifier.height(Space.xxl))
            }
        }
    }

    if (adding) {
        LinkDialog(null, onDismiss = { adding = false }, onRemove = null) { raw, title -> vm.put(raw, title).also { if (it == null) adding = false } }
    }
    editing?.let { i ->
        val link = state.links.getOrNull(i)
        if (link == null) {
            editing = null
        } else {
            LinkDialog(link, onDismiss = { editing = null }, onRemove = { editing = null; vm.remove(i) }) { raw, title ->
                vm.put(raw, title, i).also { if (it == null) editing = null }
            }
        }
    }
    if (discardAsk) {
        AlertDialog(
            // Dialogs are their own window: keep test tags visible to UI automation.
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            onDismissRequest = { discardAsk = false },
            containerColor = c.surface,
            title = { Text("Discard your changes?", style = HopTheme.type.title, color = c.text) },
            text = { Text("Your links stay as they were.", style = HopTheme.type.callout, color = c.secondary) },
            confirmButton = {
                TextButton(onClick = { discardAsk = false; nav.back() }, modifier = Modifier.testTag("links-discard")) {
                    Text("Discard", color = c.danger, style = HopTheme.type.label)
                }
            },
            dismissButton = { TextButton(onClick = { discardAsk = false }) { Text("Keep editing", color = c.text, style = HopTheme.type.label) } },
        )
    }
}

private val ROW_HEIGHT = 64.dp

/** The list, with a drag handle per row. Rows are all [ROW_HEIGHT] tall, so a drag maps to a position directly. */
@Composable
private fun ReorderableLinks(links: List<ProfileLink>, onMove: (Int, Int) -> Unit, onTap: (Int) -> Unit) {
    val c = HopTheme.colors
    val rowPx = with(LocalDensity.current) { ROW_HEIGHT.toPx() }
    var dragging by remember { mutableIntStateOf(-1) }
    var offset by remember { mutableFloatStateOf(0f) }
    val currentLinks by rememberUpdatedState(links)
    val move by rememberUpdatedState(onMove)
    Column {
        links.forEachIndexed { i, link ->
            val lifted = i == dragging
            Column(
                Modifier
                    .zIndex(if (lifted) 1f else 0f)
                    .graphicsLayer { translationY = if (lifted) offset else 0f; shadowElevation = if (lifted) 8f else 0f }
                    .background(c.background),
            ) {
                LinkLine(
                    link,
                    Modifier
                        .height(ROW_HEIGHT)
                        .clickable { onTap(i) }
                        .padding(start = Space.page)
                        .testTag("link-row-$i"),
                ) {
                    Box(
                        Modifier
                            .size(48.dp)
                            .pointerInput(Unit) {
                                detectVerticalDragGestures(
                                    onDragStart = { dragging = currentLinks.indexOf(link); offset = 0f },
                                    onDragEnd = { dragging = -1; offset = 0f },
                                    onDragCancel = { dragging = -1; offset = 0f },
                                ) { change, dy ->
                                    change.consume()
                                    if (dragging < 0) return@detectVerticalDragGestures
                                    offset += dy
                                    // Crossing half a row swaps with the neighbour; the offset carries over.
                                    if (offset > rowPx / 2 && dragging < currentLinks.lastIndex) {
                                        move(dragging, dragging + 1); dragging += 1; offset -= rowPx
                                    } else if (offset < -rowPx / 2 && dragging > 0) {
                                        move(dragging, dragging - 1); dragging -= 1; offset += rowPx
                                    }
                                }
                            }
                            .semantics { contentDescription = "Reorder" }
                            .testTag("link-grip-$i"),
                        contentAlignment = Alignment.Center,
                    ) { Icon(HopIcons.Grip, null, Modifier.size(20.dp), tint = c.tertiary) }
                }
                if (i < links.lastIndex) Hairline(Modifier.padding(start = 60.dp))
            }
        }
    }
}

/** Adds or edits one link: the address and an optional title, with a live preview of how it shows. */
@Composable
private fun LinkDialog(link: ProfileLink?, onDismiss: () -> Unit, onRemove: (() -> Unit)?, onSave: (String, String) -> String?) {
    val c = HopTheme.colors
    var url by remember { mutableStateOf(link?.url.orEmpty()) }
    var title by remember { mutableStateOf(link?.title.orEmpty()) }
    var problem by remember { mutableStateOf<String?>(null) }
    val preview = remember(url) { runCatching { ProfileLinks.normalise(url) }.getOrNull() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (link == null) runCatching { focus.requestFocus() } }
    AlertDialog(
        // Dialogs are their own window: keep test tags visible to UI automation.
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text(if (link == null) "Add a link" else "Edit link", style = HopTheme.type.title, color = c.text) },
        text = {
            Column(Modifier.imePadding()) {
                DialogField(
                    url, { url = it.take(ProfileLinks.URL_MAX_BYTES); problem = null },
                    hint = "github.com/you", keyboard = KeyboardType.Uri,
                    modifier = Modifier.focusRequester(focus).testTag("link-url-field"),
                )
                Spacer(Modifier.height(Space.s))
                DialogField(
                    title, { title = it.replace("\n", "").take(ProfileLinks.TITLE_MAX) },
                    hint = "Title (optional)", keyboard = KeyboardType.Text,
                    modifier = Modifier.testTag("link-title-field"),
                )
                Spacer(Modifier.height(Space.m))
                when {
                    problem != null -> Text(problem!!, style = HopTheme.type.caption, color = c.danger, modifier = Modifier.testTag("link-problem"))
                    preview != null -> LinkLine(ProfileLink(preview, ProfileLinks.cleanTitle(title)), Modifier.testTag("link-preview"))
                    else -> Text("Web, email and UPI links. Titles are optional.", style = HopTheme.type.caption, color = c.secondary)
                }
                if (onRemove != null) {
                    Spacer(Modifier.height(Space.m))
                    Text(
                        "Remove link",
                        style = HopTheme.type.label, color = c.danger,
                        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onRemove).padding(vertical = 6.dp).testTag("link-remove"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { problem = onSave(url, title) }, enabled = url.isNotBlank()) {
                Text(if (link == null) "Add" else "Done", color = if (url.isNotBlank()) c.text else c.tertiary, style = HopTheme.type.label, modifier = Modifier.testTag("link-ok"))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = c.text, style = HopTheme.type.label) } },
    )
}

@Composable
private fun DialogField(value: String, onChange: (String) -> Unit, hint: String, keyboard: KeyboardType, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Box(Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(10.dp)).padding(12.dp)) {
        if (value.isEmpty()) Text(hint, style = HopTheme.type.body, color = c.tertiary)
        BasicTextField(
            value, onChange,
            singleLine = true,
            textStyle = HopTheme.type.body.copy(color = c.text),
            cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Next, autoCorrectEnabled = false),
            modifier = modifier.fillMaxWidth(),
        )
    }
}

/** Edit profile's row subtitle for links. */
internal fun linksLine(links: List<ProfileLink>): String = when (links.size) {
    0 -> "Add GitHub, a website, a playlist…"
    1 -> ProfileLinks.label(links[0])
    else -> "${ProfileLinks.label(links[0])} and ${links.size - 1} more"
}
