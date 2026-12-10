package social.hop.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.model.HopEvent
import social.hop.data.model.Limits
import social.hop.data.model.PhotoAlbum
import social.hop.data.model.Post
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.PostList
import social.hop.ui.common.PostListViewModel
import social.hop.ui.common.PostPager
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.common.rememberPostActions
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

/** Screens behind Edit profile. Registered in HopRoot (marked `// profile`). */
object ProfileRoutes {
    const val ALBUMS = "editProfile/albums"
    const val ARCHIVE = "editProfile/archive"
    const val LINKS = "editProfile/links"
}

// ---- Albums --------------------------------------------------------------------------------------------------------

data class AlbumsState(
    val loading: Boolean = true,
    val albums: List<PhotoAlbum> = emptyList(),
    /** The album others see first (null: all media). */
    val shownFirst: String? = null,
    /** My media to choose from when making an album (null until loaded). */
    val choices: List<Post>? = null,
)

class AlbumsViewModel(private val container: AppContainer) : androidx.lifecycle.ViewModel() {
    private val backend get() = container.backend
    private val _state = MutableStateFlow(AlbumsState())
    val state = _state.asStateFlow()

    init {
        load()
        viewModelScope.launch {
            backend.events.filter { it is HopEvent.TimelineChanged || it is HopEvent.ProfilesChanged }.collect { load() }
        }
    }

    private fun load() {
        viewModelScope.launch {
            val me = runCatching { backend.me() }.getOrNull() ?: return@launch
            val albums = runCatching { backend.photoAlbums(me.feed) }.getOrNull()
            val first = runCatching { backend.defaultAlbum(me.feed) }.getOrNull()
            _state.update { s ->
                val list = albums ?: s.albums
                s.copy(loading = false, albums = list, shownFirst = first?.takeIf { n -> list.any { it.name == n } })
            }
        }
    }

    fun loadChoices() {
        _state.update { it.copy(choices = null) }
        viewModelScope.launch {
            val me = runCatching { backend.me() }.getOrNull() ?: return@launch
            val list = runCatching { loadMediaPage(me.feed, 60, null) { n, before -> backend.postsBy(me.feed, n, before) } }.getOrDefault(emptyList())
            _state.update { it.copy(choices = list) }
        }
    }

    fun create(name: String, chosen: List<Post>) {
        viewModelScope.launch {
            runCatching { chosen.forEach { backend.setPhotoAlbum(it.id, name) } }
                .onSuccess {
                    load()
                    container.toast(
                        if (chosen.isEmpty()) albumTitle(name)?.let { "Media you add to “$it” will show as an album" } ?: "An album shows once it has media in it"
                        else albumTitle(name)?.let { "Album “$it” created" } ?: "Album created",
                    )
                }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }

    fun rename(from: String, to: String) {
        viewModelScope.launch {
            runCatching { backend.renamePhotoAlbum(from, to) }
                .onSuccess { load(); container.toast(albumTitle(to)?.let { "Renamed to “$it”" } ?: "The album has no name now") }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }

    fun delete(name: String) {
        viewModelScope.launch {
            runCatching { backend.deletePhotoAlbum(name) }
                .onSuccess { load(); container.toast("Album deleted. Its media is still on your profile.") }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }

    /** Makes [name] the album others see first, or all media again when null. */
    fun showFirst(name: String?) {
        viewModelScope.launch {
            runCatching { backend.setDefaultAlbum(name) }
                .onSuccess {
                    _state.update { it.copy(shownFirst = name) }
                    container.toast(
                        when {
                            name == null -> "Others now see all your media first"
                            albumTitle(name) == null -> "Others now see this album first"
                            else -> "Others now see “${albumTitle(name)}” first"
                        },
                    )
                }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }
}

/** Edit profile → Albums: the pages of my Media tab, and which one others see first. */
@Composable
fun AlbumsScreen() {
    val vm = hopViewModel { AlbumsViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    var manage by remember { mutableStateOf<PhotoAlbum?>(null) }
    var naming by remember { mutableStateOf(false) }
    var chooseFor by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<PhotoAlbum?>(null) }
    var deleting by remember { mutableStateOf<PhotoAlbum?>(null) }
    val canAdd = state.albums.size < Limits.ALBUMS_MAX

    Column(Modifier.fillMaxSize().background(c.background).testTag("albums-screen")) {
        HopTopBar("Albums", onBack = nav::back)
        when {
            state.loading -> CenteredLoader()
            state.albums.isEmpty() -> EmptyState(
                title = "No albums yet",
                body = "Albums turn your media into pages people swipe through on your profile: trips, people, projects.",
                action = "New album",
                onAction = { naming = true },
            )
            else -> LazyColumn(Modifier.weight(1f)) {
                item("all") {
                    AlbumLine(
                        title = "All media",
                        detail = "Everything you share as media",
                        first = state.shownFirst == null,
                        tag = "album-row-all",
                    ) { vm.showFirst(null) }
                    Hairline(Modifier.padding(start = Space.page))
                }
                items(state.albums, key = { it.name }) { a ->
                    AlbumLine(
                        title = albumTitle(a.name) ?: "Untitled album",
                        detail = if (a.count == 1) "1 post" else "${a.count} posts",
                        first = state.shownFirst == a.name,
                        tag = "album-row-${a.name}",
                    ) { manage = a }
                    Hairline(Modifier.padding(start = Space.page))
                }
                item("footer") {
                    Text(
                        "The album marked “Shown first” is what people see when they open your Media. Tap an album to change it.",
                        style = HopTheme.type.caption, color = c.secondary,
                        modifier = Modifier.padding(horizontal = Space.page, vertical = Space.m),
                    )
                    if (canAdd) {
                        PillButton(
                            "New album", { naming = true }, style = ButtonStyle.Outline, small = true, leading = HopIcons.Plus,
                            modifier = Modifier.padding(horizontal = Space.page, vertical = Space.s).testTag("album-new"),
                        )
                    }
                    Spacer(Modifier.height(Space.xxl))
                }
            }
        }
    }

    manage?.let { a ->
        val isFirst = state.shownFirst == a.name
        HopSheet({ manage = null }, tag = "album-manage") {
            Text(albumTitle(a.name) ?: "Untitled album", style = HopTheme.type.title, color = c.text)
            Spacer(Modifier.height(Space.m))
            SheetRow(if (isFirst) "Show all media first instead" else "Show this album first", "album-show-first") {
                manage = null
                vm.showFirst(if (isFirst) null else a.name)
            }
            Hairline()
            SheetRow("Rename", "album-rename") { manage = null; renaming = a }
            Hairline()
            SheetRow("Delete album", "album-delete", destructive = true) { manage = null; deleting = a }
        }
    }
    if (naming) {
        AlbumNameDialog("New album", null, "Next", onDismiss = { naming = false }) { name ->
            naming = false
            chooseFor = name ?: nextUnnamedAlbum(state.albums.map { it.name })
            vm.loadChoices()
        }
    }
    chooseFor?.let { name ->
        AlbumPhotoChooser(name, state.choices, onDismiss = { chooseFor = null }) { picked ->
            chooseFor = null
            vm.create(name, picked)
        }
    }
    renaming?.let { a ->
        AlbumNameDialog("Rename album", a.name, "Rename", onDismiss = { renaming = null }) { name ->
            renaming = null
            // Clearing the name gives the album a numbered internal one (unless it had none already).
            val to = name ?: if (isUnnamedAlbum(a.name)) a.name else nextUnnamedAlbum(state.albums.map { it.name })
            if (to != a.name) vm.rename(a.name, to)
        }
    }
    deleting?.let { a ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = c.surface,
            title = { Text(albumTitle(a.name)?.let { "Delete “$it”?" } ?: "Delete this album?", style = HopTheme.type.title, color = c.text) },
            text = { Text("The album page goes away. Its media stays on your profile.", style = HopTheme.type.callout, color = c.secondary) },
            confirmButton = { TextButton(onClick = { deleting = null; vm.delete(a.name) }) { Text("Delete album", color = c.danger, style = HopTheme.type.label) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel", color = c.text, style = HopTheme.type.label) } },
        )
    }
}

@Composable
private fun AlbumLine(title: String, detail: String, first: Boolean, tag: String, onClick: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick).padding(horizontal = Space.page, vertical = Space.m).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = HopTheme.type.headline, color = c.text)
            Text(detail, style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"), color = c.secondary, modifier = Modifier.padding(top = Space.xxs))
        }
        if (first) {
            Text(
                "Shown first",
                style = HopTheme.type.caption.copy(fontWeight = FontWeight.Medium),
                color = c.secondary,
                modifier = Modifier.background(c.raised, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
            )
            Spacer(Modifier.width(Space.s))
        }
        Icon(HopIcons.Chevron, null, Modifier.size(18.dp), tint = c.tertiary)
    }
}

@Composable
internal fun SheetRow(text: String, tag: String, destructive: Boolean = false, onClick: () -> Unit) {
    val c = HopTheme.colors
    Text(
        text,
        style = HopTheme.type.body,
        color = if (destructive) c.danger else c.text,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp).testTag(tag),
    )
}

// ---- Archive -------------------------------------------------------------------------------------------------------

class ArchiveViewModel(container: AppContainer) : PostListViewModel(container) {
    private var me: String? = null

    /** What I archived: media, and posts with pictures archived before Media held only media. */
    val archived = PostPager(viewModelScope) { l, b ->
        val f = me ?: backend.me().feed.also { me = it }
        loadArchivePage(f, l, b) { n, before -> backend.archivedPosts(n, before) }
    }

    override fun pagers() = listOf(archived)

    init {
        archived.start()
    }

    fun unarchive(post: Post) {
        viewModelScope.launch {
            runCatching { backend.unarchivePost(post.id) }
                .onSuccess {
                    archived.remove(post.id)
                    container.toast("Back on your profile")
                }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }

    override fun delete(post: Post) {
        archived.remove(post.id)
        super.delete(post)
    }
}

/** Edit profile → Archived media: only I see it; each post can go back on my profile, or be deleted. */
@Composable
fun ArchiveScreen() {
    val vm = hopViewModel { ArchiveViewModel(it) }
    val state by vm.archived.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val actions = rememberPostActions(vm)
    val c = HopTheme.colors
    val grid by LocalAppContainer.current.photoGrid.collectAsStateWithLifecycle()
    var manage by remember { mutableStateOf<Post?>(null) }
    var deleteConfirm by remember { mutableStateOf<Post?>(null) }
    var feedAt by rememberSaveable { mutableStateOf<String?>(null) }
    val from = feedAt
    if (from != null) {
        ProfileMediaFeed(
            title = "Archived",
            state = state,
            startKey = from,
            actions = actions,
            onBack = { feedAt = null },
            onRefresh = vm.archived::refresh,
            onLoadMore = vm.archived::loadMore,
            onRetry = vm.archived::retry,
        )
        return
    }
    Column(Modifier.fillMaxSize().background(c.background).testTag("archive-screen")) {
        HopTopBar("Archived media", onBack = nav::back)
        PostList(
            state = state.copy(items = state.items.filter { it.images.isNotEmpty() && !it.deleted }),
            actions = actions,
            onRefresh = { vm.archived.refresh() },
            onLoadMore = vm.archived::loadMore,
            onRetry = vm.archived::retry,
            testTag = "archive-list",
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 96.dp),
            gridColumns = grid.columns,
            gridRow = { row -> PhotoGridRow(row, grid, onOpen = { feedAt = it.rowKey }, onManage = { manage = it }) },
            header = {
                item("archive-note") {
                    Text(
                        "Only you can see these. Updated Hop apps hide them from your profile; copies people already have may still show them. Press and hold to put one back.",
                        style = HopTheme.type.callout, color = c.secondary,
                        modifier = Modifier.padding(horizontal = Space.page, vertical = Space.m),
                    )
                }
            },
            empty = {
                EmptyState(
                    title = "Nothing archived",
                    body = "Press and hold media on your profile and choose Archive to hide it without deleting it.",
                    action = "Go to your profile",
                    onAction = { nav.tab(Routes.ME) },
                )
            },
        )
    }
    manage?.let { post ->
        HopSheet({ manage = null }, tag = "archive-manage") {
            Text("Archived post", style = HopTheme.type.title, color = c.text)
            Spacer(Modifier.height(Space.m))
            SheetRow("Put back on profile", "unarchive-photo") { manage = null; vm.unarchive(post) }
            Hairline()
            SheetRow("Delete", "delete-photo", destructive = true) { manage = null; deleteConfirm = post }
        }
    }
    deleteConfirm?.let { post ->
        AlertDialog(
            onDismissRequest = { deleteConfirm = null },
            containerColor = c.surface,
            title = { Text("Delete this post?", style = HopTheme.type.title, color = c.text) },
            text = {
                Text(
                    "Friends' phones drop it as they sync. Copies others already hold can't be recalled.",
                    style = HopTheme.type.callout, color = c.secondary,
                )
            },
            confirmButton = { TextButton(onClick = { deleteConfirm = null; vm.delete(post) }) { Text("Delete", color = c.danger, style = HopTheme.type.label) } },
            dismissButton = { TextButton(onClick = { deleteConfirm = null }) { Text("Cancel", color = c.text, style = HopTheme.type.label) } },
        )
    }
}
