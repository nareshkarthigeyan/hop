package social.hop.ui.profile

import social.hop.ui.tabSwipe
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.PhotoGridStyle
import social.hop.data.model.HopEvent
import social.hop.data.model.PhotoAlbum
import social.hop.data.model.Post
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.PostList
import social.hop.ui.common.PostListViewModel
import social.hop.ui.common.PostPager
import social.hop.ui.common.loadFiltered
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.common.rememberPostActions
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.EmptyState
import social.hop.ui.components.ErrorState
import social.hop.ui.components.FollowButton
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopBadge
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopMenu
import social.hop.ui.components.HopMenuItem
import social.hop.ui.components.HopSheet
import social.hop.ui.components.HopTabs
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.components.ReachDiagram
import social.hop.ui.components.shared
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.Format
import social.hop.util.rememberHaptics

/** Photos is the first tab, so a profile opens on the photo grid. Then Posts, Replies, Likes. */
private const val PHOTOS_TAB = 0

data class ProfileState(
    val profile: Profile? = null,
    val me: Profile? = null,
    /** People two hops from me (for the reach diagram). */
    val networkSize: Int = 0,
    val loading: Boolean = true,
    val error: String? = null,
)

class ProfileViewModel(container: AppContainer, private val feedArg: String?) : PostListViewModel(container) {
    private val _state = MutableStateFlow(ProfileState())
    val state = _state.asStateFlow()
    private var feed: String? = feedArg

    /** Posts only: photos have their own tab and are not listed here. */
    val posts = PostPager(viewModelScope) { l, b ->
        val f = requireFeed()
        loadFiltered(l, b, { n, before -> backend.postsBy(f, n, before) }) { !it.isPhoto }
    }

    private val _archivedView = MutableStateFlow(false)
    /** My own profile only: the grid shows the photos I archived instead of the rest. */
    val archivedView = _archivedView.asStateFlow()

    private val _albums = MutableStateFlow<List<PhotoAlbum>>(emptyList())
    /** Their photo albums, shown as tabs above the grid. */
    val albums = _albums.asStateFlow()
    private val _album = MutableStateFlow<String?>(null)
    /** The album being shown; null shows every photo. */
    val album = _album.asStateFlow()
    private val _choices = MutableStateFlow<List<Post>?>(null)
    /** My photos to choose from when making an album (null until loaded). */
    val choices = _choices.asStateFlow()

    /**
     * Their own posts that carry images, for the grid. The archive view (mine only) lists the
     * photos I archived instead; the ordinary lists never include them.
     */
    val photos = PostPager(viewModelScope) { l, b ->
        val f = requireFeed()
        loadPhotoPage(f, l, b) { n, before ->
            val album = _album.value
            when {
                _archivedView.value -> backend.archivedPosts(n, before)
                album != null -> backend.albumPhotos(f, album, n, before)
                else -> backend.postsBy(f, n, before)
            }
        }
    }
    val replies = PostPager(viewModelScope) { l, b -> backend.repliesBy(requireFeed(), l, b) }
    val likes = PostPager(viewModelScope) { l, b -> backend.likesBy(requireFeed(), l, b) }

    // Same order as the tabs: Photos, Posts, Replies, Likes.
    override fun pagers() = listOf(photos, posts, replies, likes)

    private fun requireFeed(): String = feed ?: error("profile not loaded")

    init {
        load()
        viewModelScope.launch {
            backend.events.filter { it is HopEvent.TimelineChanged || it is HopEvent.ProfilesChanged }.collect {
                load(silent = true)
                pagers().forEach { it.reloadSilently() }
            }
        }
    }

    fun load(silent: Boolean = false) {
        viewModelScope.launch {
            runCatching {
                val me = backend.me()
                val f = feed ?: me.feed
                feed = f
                val p = (if (f == me.feed) me else backend.profile(f))
                    .let { it.copy(blocked = it.blocked || container.feedLocal.isBlocked(it.feed)) } // feed: local blocks
                val status = runCatching { backend.status() }.getOrNull()
                val network = status?.let { (it.feeds - me.followingCount - 1).coerceAtLeast(0) } ?: 0
                ProfileState(profile = p, me = me, networkSize = network, loading = false)
            }.onSuccess { s ->
                _state.value = s
                photos.start()
                refreshAlbums()
            }.onFailure { e ->
                if (!silent) _state.update { it.copy(loading = false, error = e.friendly()) }
            }
        }
    }

    fun startTab(i: Int) = pagers()[i].start()

    private fun refreshAlbums() {
        val f = feed ?: return
        viewModelScope.launch {
            val list = runCatching { backend.photoAlbums(f) }.getOrDefault(emptyList())
            _albums.value = list
            // The album I was looking at is gone (renamed, deleted, emptied): back to every photo.
            if (_album.value != null && list.none { it.name == _album.value }) {
                _album.value = null
                photos.retry()
            }
        }
    }

    fun selectAlbum(name: String?) {
        if (_album.value == name && !_archivedView.value) return
        _archivedView.value = false
        _album.value = name
        photos.retry()
    }

    /** Puts one of my photos in [album] (null takes it out). */
    fun setAlbum(post: Post, album: String?) {
        viewModelScope.launch {
            runCatching { backend.setPhotoAlbum(post.id, album) }
                .onSuccess {
                    photos.retry()
                    refreshAlbums()
                    container.toast(if (album == null) "Removed from the album" else "Added to $album")
                }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }

    /** Loads my photos for the album maker. */
    fun loadChoices() {
        val f = feed ?: return
        _choices.value = null
        viewModelScope.launch {
            _choices.value = runCatching { loadPhotoPage(f, 60, null) { n, before -> backend.postsBy(f, n, before) } }.getOrDefault(emptyList())
        }
    }

    fun clearChoices() {
        _choices.value = null
    }

    fun createAlbum(name: String, chosen: List<Post>) {
        viewModelScope.launch {
            runCatching { chosen.forEach { backend.setPhotoAlbum(it.id, name) } }
                .onSuccess {
                    refreshAlbums()
                    if (chosen.isNotEmpty()) {
                        _archivedView.value = false
                        _album.value = name
                        photos.retry()
                        container.toast("Album “$name” created")
                    } else {
                        container.toast("Photos you add to “$name” will appear as an album")
                    }
                }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }

    fun renameAlbum(from: String, to: String) {
        viewModelScope.launch {
            runCatching { backend.renamePhotoAlbum(from, to) }
                .onSuccess {
                    if (_album.value == from) _album.value = to
                    refreshAlbums()
                    photos.retry()
                    container.toast("Renamed to “$to”")
                }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }

    fun deleteAlbum(name: String) {
        viewModelScope.launch {
            runCatching { backend.deletePhotoAlbum(name) }
                .onSuccess {
                    if (_album.value == name) _album.value = null
                    refreshAlbums()
                    photos.retry()
                    container.toast("Album deleted. The photos are still on your profile.")
                }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }

    fun setGridStyle(style: PhotoGridStyle) {
        viewModelScope.launch { container.prefs.setPhotoGrid(style) }
    }

    fun setArchivedView(on: Boolean) {
        if (_archivedView.value == on) return
        _archivedView.value = on
        photos.retry()
    }

    /** Hides one of my photos from my profile and from everyone's feeds that understand archiving. */
    fun archive(post: Post) {
        viewModelScope.launch {
            runCatching { backend.archivePost(post.id) }
                .onSuccess {
                    photos.remove(post.id)
                    container.toast("Archived. It disappears from friends' phones as they sync.")
                    load(silent = true)
                }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }

    fun unarchive(post: Post) {
        viewModelScope.launch {
            runCatching { backend.unarchivePost(post.id) }
                .onSuccess {
                    photos.remove(post.id)
                    container.toast("Back on your profile")
                    load(silent = true)
                }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }

    fun toggleFollow() {
        val p = _state.value.profile ?: return
        val now = !p.iFollow
        _state.update { it.copy(profile = p.copy(iFollow = now, followersCount = p.followersCount + if (now) 1 else -1, hop = if (now) 1 else p.hop)) }
        viewModelScope.launch {
            runCatching { if (now) backend.follow(p.feed) else backend.unfollow(p.feed) }
                .onSuccess { load(silent = true) }
                .onFailure { e -> _state.update { it.copy(profile = p) }; container.toast(e.friendly()) }
        }
    }

    // feed: blocking is local (no public Block message): unfollow, then hide them
    // everywhere and refuse their messages and calls. Unblocking also lifts a
    // block published by an older version of Hop.
    fun toggleBlock() {
        val p = _state.value.profile ?: return
        viewModelScope.launch {
            runCatching {
                if (p.blocked) {
                    container.feedLocal.unblock(p.feed)
                    if (backend.profile(p.feed).blocked) backend.unblock(p.feed)
                } else {
                    container.feedLocal.block(p.feed)
                    if (p.iFollow) backend.unfollow(p.feed)
                }
            }
                .onSuccess {
                    container.toast(if (p.blocked) "Unblocked ${p.name}" else "Blocked. You won't see ${p.name} anywhere, and their messages and calls won't reach you.")
                    load(silent = true)
                }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }
}

@Composable
fun ProfileScreen(feed: String?, sharedKey: String?, isTab: Boolean = false) {
    val vm = hopViewModel(key = "profile-${feed ?: "me"}") { ProfileViewModel(it, feed) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val actions = rememberPostActions(vm)
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val pager = listOf(vm.photos, vm.posts, vm.replies, vm.likes)[tab]
    val pagedRaw by pager.state.collectAsStateWithLifecycle()
    // On a tab switch the collected state keeps the previous tab's list for a frame,
    // which would be drawn as a grid: only ever show posts with images there.
    val paged = remember(pagedRaw, tab) {
        if (tab == PHOTOS_TAB) pagedRaw.copy(items = pagedRaw.items.filter { it.images.isNotEmpty() && !it.deleted }) else pagedRaw
    }
    val list = rememberLazyListState()
    val c = HopTheme.colors
    var blockConfirm by remember { mutableStateOf(false) }
    val haptics = rememberHaptics()
    val startCall = social.hop.ui.call.rememberCallStarter()
    val archivedView by vm.archivedView.collectAsStateWithLifecycle()
    val gridStyle by social.hop.ui.common.LocalAppContainer.current.photoGrid.collectAsStateWithLifecycle()
    val albums by vm.albums.collectAsStateWithLifecycle()
    val album by vm.album.collectAsStateWithLifecycle()
    val choices by vm.choices.collectAsStateWithLifecycle()
    var newAlbum by remember { mutableStateOf(false) }          // asking for a name
    var chooseFor by remember { mutableStateOf<String?>(null) } // name chosen: pick photos
    var pickAlbumFor by remember { mutableStateOf<Post?>(null) }
    var newAlbumFor by remember { mutableStateOf<Post?>(null) } // name a new album for this one photo
    var renameAlbum by remember { mutableStateOf(false) }
    var deleteAlbumConfirm by remember { mutableStateOf(false) }
    var manage by remember { mutableStateOf<Post?>(null) }
    var deleteConfirm by remember { mutableStateOf<Post?>(null) }
    // Whatever tab is showing (also after the screen is recreated) needs its list started.
    androidx.compose.runtime.LaunchedEffect(tab, state.profile?.feed) { if (state.profile != null) vm.startTab(tab) }

    // Swiping onto the Profile tab opens Posts; the bar opens the tab you last picked here.
    val swipeState = social.hop.ui.common.LocalAppContainer.current.tabSwipe
    androidx.compose.runtime.LaunchedEffect(isTab) {
        if (isTab) {
            swipeState.profileTab.collect { t ->
                if (t != null) {
                    if (tab != t) {
                        tab = t
                        vm.startTab(t)
                    }
                    swipeState.profileTab.value = null
                }
            }
        }
    }
    Column(Modifier.fillMaxSize().background(c.background).then(if (isTab) Modifier.tabSwipe(Routes.ME) else Modifier)) {
        val p = state.profile
        HopTopBar(
            title = if (list.firstVisibleItemIndex > 0) p?.name else null,
            onBack = if (isTab) null else nav::back,
            showDivider = list.firstVisibleItemIndex > 0,
            actions = {
                if (p?.isMe == true) {
                    // The pencil edits the profile (same tag the tests and e2e drivers use); + asks what to share.
                    HopIconButton(HopIcons.Pen, "Edit profile", { nav.go(Routes.EDIT_PROFILE) }, modifier = Modifier.testTag("edit-profile"))
                    var addMenu by remember { mutableStateOf(false) }
                    Box {
                        HopIconButton(HopIcons.Plus, "New", { addMenu = true }, modifier = Modifier.testTag("new-photo"))
                        HopMenu(addMenu, { addMenu = false }) {
                            HopMenuItem("Photo", HopIcons.Photo) { addMenu = false; nav.go(Routes.NEW_PHOTO) }
                            HopMenuItem("Post", HopIcons.Pen) { addMenu = false; nav.compose() }
                        }
                    }
                    HopIconButton(HopIcons.Qr, "Invite", { nav.go(Routes.INVITE) })
                    Box {
                        HopIconButton(HopIcons.Settings, "Settings", { nav.go(Routes.SETTINGS) }, modifier = Modifier.testTag("open-settings"))
                        social.hop.ui.update.UpdateDot(Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 10.dp))
                    }
                } else if (p != null) {
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        HopIconButton(HopIcons.More, "More", { menu = true })
                        HopMenu(menu, { menu = false }) {
                            HopMenuItem(if (p.blocked) "Unblock" else "Block", HopIcons.Block, destructive = !p.blocked) {
                                menu = false
                                if (p.blocked) vm.toggleBlock() else blockConfirm = true
                            }
                        }
                    }
                }
            },
        )
        // Photos are pages: All first, then one per album. Swipe the grid sideways to move between them.
        val pageNames = remember(albums) { listOf<String?>(null) + albums.map { it.name } }
        val pageIndex = pageNames.indexOf(album).coerceAtLeast(0)
        val swipePages = tab == PHOTOS_TAB && !archivedView && albums.isNotEmpty()
        val pages = androidx.compose.runtime.rememberUpdatedState(pageIndex to pageNames)
        val swipe = if (swipePages) {
            Modifier.pointerInput(Unit) {
                var dx = 0f
                val threshold = 72.dp.toPx()
                detectHorizontalDragGestures(
                    onDragStart = { dx = 0f },
                    onDragCancel = { dx = 0f },
                    onDragEnd = {
                        val (i, names) = pages.value
                        val to = swipeTarget(i, dx, threshold, names.size)
                        if (to != i) {
                            haptics.select()
                            vm.selectAlbum(names[to])
                        }
                        dx = 0f
                    },
                    onHorizontalDrag = { _, d -> dx += d },
                )
            }
        } else {
            Modifier
        }
        when {
            state.loading -> CenteredLoader()
            p == null -> ErrorState(state.error ?: "Couldn't find this person.", onRetry = { vm.load() })
            else -> Box(Modifier.fillMaxSize().then(swipe)) { PostList(
                state = paged,
                actions = actions,
                onRefresh = { pager.refresh(); vm.load(silent = true) },
                onLoadMore = pager::loadMore,
                onRetry = pager::retry,
                listState = list,
                testTag = "profile-list",
                gridColumns = if (tab == PHOTOS_TAB) gridStyle.columns else 0,
                gridRow = { row ->
                    PhotoGridRow(row, gridStyle, onOpen = { nav.thread(it.id) }, onManage = if (p.isMe) ({ post -> manage = post }) else null)
                },
                header = {
                    item("header") {
                        ProfileHeader(
                            p = p,
                            me = state.me,
                            networkSize = state.networkSize,
                            sharedKey = sharedKey,
                            onFollow = { haptics.tick(); vm.toggleFollow() },
                            onMessage = { nav.chat(p.feed) },
                            onCall = { startCall(p, false) },
                            onFollowing = { nav.follows(p.feed, "following") },
                            onFollowers = { nav.follows(p.feed, "followers") },
                            onPosts = { haptics.select(); tab = 1; vm.startTab(1) },
                            onPhotos = { haptics.select(); tab = PHOTOS_TAB; vm.startTab(PHOTOS_TAB) },
                            onAvatar = { nav.go(Routes.EDIT_PROFILE) },
                        )
                    }
                    stickyHeader("tabs") {
                        HopTabs(listOf("Photos", "Posts", "Replies", "Likes"), tab, onSelect = { haptics.select(); if (isTab) swipeState.pick(Routes.ME, it); tab = it; vm.startTab(it) })
                    }
                    if (swipePages) {
                        // The album's name shows only on an album page; "All" has no title. Dots show how many pages there are.
                        item("album-page") { AlbumPageHeader(pages = pageNames.size, index = pageIndex, title = album) }
                    }
                    if (tab == PHOTOS_TAB) {
                        item("photo-tools") {
                            Row(Modifier.fillMaxWidth().padding(horizontal = Space.page), verticalAlignment = Alignment.CenterVertically) {
                                var menu by remember { mutableStateOf(false) }
                                Box {
                                    Row(
                                        Modifier.clickable { haptics.select(); menu = true }.padding(vertical = 12.dp).testTag("grid-style"),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("Grid: ${gridStyle.title}", style = HopTheme.type.label, color = c.secondary)
                                        Icon(HopIcons.Chevron, null, Modifier.padding(start = 4.dp).size(14.dp).rotate(90f), tint = c.secondary)
                                    }
                                    HopMenu(menu, { menu = false }) {
                                        PhotoGridStyle.entries.forEach { s ->
                                            HopMenuItem(s.title, if (s == gridStyle) HopIcons.Check else null) { menu = false; vm.setGridStyle(s) }
                                        }
                                    }
                                }
                                Spacer(Modifier.weight(1f))
                                if (p.isMe && album != null && !archivedView) {
                                    Text(
                                        "Rename", style = HopTheme.type.label, color = c.secondary,
                                        modifier = Modifier.clickable { renameAlbum = true }.padding(vertical = 12.dp, horizontal = 8.dp).testTag("album-rename"),
                                    )
                                    Text(
                                        "Delete album", style = HopTheme.type.label, color = c.danger,
                                        modifier = Modifier.clickable { deleteAlbumConfirm = true }.padding(vertical = 12.dp, horizontal = 8.dp).testTag("album-delete"),
                                    )
                                }
                                if (p.isMe && album == null && !archivedView && albums.size < social.hop.data.model.Limits.ALBUMS_MAX) {
                                    Text(
                                        "New album", style = HopTheme.type.label, color = c.secondary,
                                        modifier = Modifier.clickable { haptics.select(); newAlbum = true }.padding(vertical = 12.dp, horizontal = 8.dp).testTag("album-new"),
                                    )
                                }
                                if (p.isMe) {
                                    Text(
                                        if (archivedView) "Back to photos" else "Archived",
                                        style = HopTheme.type.label, color = c.secondary,
                                        modifier = Modifier.clickable { haptics.select(); vm.setArchivedView(!archivedView) }
                                            .padding(vertical = 12.dp).testTag("archived-toggle"),
                                    )
                                }
                            }
                        }
                    }
                },
                empty = {
                    val who = if (p.isMe) "You haven't" else "${p.name} hasn't"
                    EmptyState(
                        title = when (tab) {
                            PHOTOS_TAB -> if (archivedView) "Nothing archived" else "No photos yet"
                            1 -> "No posts yet"
                            2 -> "No replies yet"
                            else -> "No likes yet"
                        },
                        body = when (tab) {
                            PHOTOS_TAB -> when {
                                archivedView -> "Photos you archive wait here, hidden from everyone else. Only you can see this list."
                                p.isMe -> "Photos you share show up here as a grid, and travel to your followers as their phones meet yours."
                                else -> "$who shared any photos that have reached your phone."
                            }
                            1 -> if (p.isMe) "Your first post will travel to your followers the next time their phones meet yours." else "$who posted anything that has reached your phone."
                            2 -> "$who replied to anyone yet."
                            else -> "$who liked anything yet."
                        },
                        action = if (tab == PHOTOS_TAB && p.isMe && !archivedView) "Share a photo" else null,
                        onAction = if (tab == PHOTOS_TAB && p.isMe && !archivedView) ({ nav.go(Routes.NEW_PHOTO) }) else null,
                    )
                },
            ) }
        }
    }

    manage?.let { post ->
        HopSheet({ manage = null }, tag = "photo-manage") {
            Text(if (archivedView) "Archived photo" else "Your photo", style = HopTheme.type.title, color = c.text)
            Spacer(Modifier.height(Space.m))
            if (!archivedView) {
                ManageRow(if (post.album != null) "Album: ${post.album}" else "Add to album", "album-photo") { manage = null; pickAlbumFor = post }
                Hairline()
            }
            ManageRow(if (archivedView) "Put back on profile" else "Archive", "archive-photo") {
                manage = null
                if (archivedView) vm.unarchive(post) else vm.archive(post)
            }
            Hairline()
            ManageRow("Delete", "delete-photo", destructive = true) { manage = null; deleteConfirm = post }
            Spacer(Modifier.height(Space.l))
        }
    }
    if (newAlbum) {
        AlbumNameDialog("New album", "", "Next", onDismiss = { newAlbum = false }) { name -> newAlbum = false; chooseFor = name; vm.loadChoices() }
    }
    chooseFor?.let { name ->
        AlbumPhotoChooser(name, choices, onDismiss = { chooseFor = null; vm.clearChoices() }) { picked ->
            chooseFor = null
            vm.clearChoices()
            vm.createAlbum(name, picked)
        }
    }
    pickAlbumFor?.let { post ->
        AlbumPickerSheet(post, albums, onDismiss = { pickAlbumFor = null }, onPick = { pickAlbumFor = null; vm.setAlbum(post, it) }, onNew = { pickAlbumFor = null; newAlbumFor = post })
    }
    newAlbumFor?.let { post ->
        AlbumNameDialog("New album", "", "Add", onDismiss = { newAlbumFor = null }) { name -> newAlbumFor = null; vm.setAlbum(post, name) }
    }
    if (renameAlbum && album != null) {
        AlbumNameDialog("Rename album", album.orEmpty(), "Rename", onDismiss = { renameAlbum = false }) { name ->
            renameAlbum = false
            vm.renameAlbum(album.orEmpty(), name)
        }
    }
    if (deleteAlbumConfirm && album != null) {
        AlertDialog(
            onDismissRequest = { deleteAlbumConfirm = false },
            containerColor = c.surface,
            title = { Text("Delete “$album”?", style = HopTheme.type.title, color = c.text) },
            text = { Text("The album tab goes away. Its photos stay on your profile.", style = HopTheme.type.callout, color = c.secondary) },
            confirmButton = { TextButton(onClick = { deleteAlbumConfirm = false; vm.deleteAlbum(album.orEmpty()) }) { Text("Delete album", color = c.danger, style = HopTheme.type.label) } },
            dismissButton = { TextButton(onClick = { deleteAlbumConfirm = false }) { Text("Cancel", color = c.text, style = HopTheme.type.label) } },
        )
    }
    deleteConfirm?.let { post ->
        AlertDialog(
            onDismissRequest = { deleteConfirm = null },
            containerColor = c.surface,
            title = { Text("Delete this photo?", style = HopTheme.type.title, color = c.text) },
            text = {
                Text(
                    "It's removed from your profile and friends' phones drop it as they sync. Copies others already hold can't be recalled. Archive hides it and lets you restore it later.",
                    style = HopTheme.type.callout, color = c.secondary,
                )
            },
            confirmButton = { TextButton(onClick = { deleteConfirm = null; vm.delete(post) }) { Text("Delete", color = c.danger, style = HopTheme.type.label) } },
            dismissButton = { TextButton(onClick = { deleteConfirm = null }) { Text("Cancel", color = c.text, style = HopTheme.type.label) } },
        )
    }

    if (blockConfirm) {
        val p = state.profile
        AlertDialog(
            onDismissRequest = { blockConfirm = false },
            containerColor = c.surface,
            title = { Text("Block ${p?.name}?", style = HopTheme.type.title, color = c.text) },
            text = {
                Text(
                    "You'll unfollow them, and you won't see their posts, replies or notifications. Their messages and calls won't reach you. This stays on your phone; they aren't told.",
                    style = HopTheme.type.callout, color = c.secondary,
                )
            },
            confirmButton = {
                TextButton(onClick = { blockConfirm = false; vm.toggleBlock() }) { Text("Block", color = c.danger, style = HopTheme.type.label) }
            },
            dismissButton = {
                TextButton(onClick = { blockConfirm = false }) { Text("Cancel", color = c.text, style = HopTheme.type.label) }
            },
        )
    }
}

@Composable
private fun ProfileHeader(
    p: Profile,
    me: Profile?,
    networkSize: Int,
    sharedKey: String?,
    onFollow: () -> Unit,
    onMessage: () -> Unit,
    onCall: () -> Unit,
    onFollowing: () -> Unit,
    onFollowers: () -> Unit,
    onPosts: () -> Unit,
    onPhotos: () -> Unit,
    onAvatar: () -> Unit,
) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    var reachSheet by remember { mutableStateOf(false) }
    if (reachSheet && me != null) ReachSheet(p, me, networkSize, onDismiss = { reachSheet = false })
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.page).padding(top = Space.s, bottom = Space.l)) {
        // Who: a big avatar, and the name set large beside it.
        Row(verticalAlignment = Alignment.CenterVertically) {
            ProfilePhoto(p, sharedKey, onAvatar)
            Spacer(Modifier.width(Space.m))
            Column(Modifier.weight(1f)) {
                Text(
                    p.name,
                    style = HopTheme.type.display,
                    color = c.text,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("profile-name"),
                )
                Text("@${p.handle}", style = HopTheme.type.callout, color = c.secondary, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
                if (p.displayName != null && p.displayName != p.generatedName) {
                    Text("Also known as ${p.generatedName}", style = HopTheme.type.caption, color = c.tertiary, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
                }
                Row(
                    Modifier.padding(top = Space.s),
                    horizontalArrangement = Arrangement.spacedBy(Space.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (me != null && !p.blocked && (p.isMe || p.hop != null)) {
                        HopBadge(
                            p.hop ?: 0,
                            label = if (p.isMe) "Your reach" else null,
                            onClick = { haptics.select(); reachSheet = true },
                            modifier = Modifier.testTag("hops-chip"),
                        )
                    } else if (!p.isMe) {
                        HopBadge(p.hop)
                    }
                    if (p.followsMe && !p.isMe) {
                        Text(
                            "Follows you",
                            style = HopTheme.type.caption.copy(fontWeight = FontWeight.Medium),
                            color = c.secondary,
                            modifier = Modifier.background(c.raised, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }

        // About: the bio, three lines with an inline "More".
        p.bio?.takeIf { it.isNotBlank() }?.let { bio ->
            var expanded by remember(bio) { mutableStateOf(false) }
            var clipped by remember(bio) { mutableStateOf(false) }
            Spacer(Modifier.height(Space.l))
            Text(
                bio,
                style = HopTheme.type.body,
                color = c.text,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) clipped = it.hasVisualOverflow },
                modifier = Modifier.testTag("profile-bio"),
            )
            if (clipped || expanded) {
                Text(
                    if (expanded) "Less" else "More",
                    style = HopTheme.type.label,
                    color = c.secondary,
                    modifier = Modifier.clickable(remember { MutableInteractionSource() }, null) { expanded = !expanded }.padding(vertical = 4.dp),
                )
            }
        }

        // Numbers: one quiet strip ruled with hairlines.
        Spacer(Modifier.height(Space.l))
        Hairline()
        Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
            StatCell(p.photosCount, if (p.photosCount == 1) "Photo" else "Photos", onPhotos, Modifier.weight(1f).testTag("stat-photos"))
            Box(Modifier.width(1.dp).fillMaxHeight().padding(vertical = 10.dp).background(c.hairline))
            StatCell(p.textPostsCount, if (p.textPostsCount == 1) "Post" else "Posts", onPosts, Modifier.weight(1f).testTag("stat-posts"))
            Box(Modifier.width(1.dp).fillMaxHeight().padding(vertical = 10.dp).background(c.hairline))
            StatCell(p.followersCount, if (p.followersCount == 1) "Follower" else "Followers", onFollowers, Modifier.weight(1f))
            Box(Modifier.width(1.dp).fillMaxHeight().padding(vertical = 10.dp).background(c.hairline))
            StatCell(p.followingCount, "Following", onFollowing, Modifier.weight(1f))
        }
        Hairline()

        // Actions on someone else's profile. On mine, editing is the pencil and sharing is + in the top bar.
        if (!p.isMe) Spacer(Modifier.height(Space.l))
        when {
            p.isMe || p.blocked -> Unit
            else -> Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                FollowButton(p.iFollow, onFollow, followsYou = p.followsMe, modifier = Modifier.testTag("follow-button"))
                if (p.reachable) {
                    PillButton("Message", onMessage, style = ButtonStyle.Outline, modifier = Modifier.testTag("message-button"))
                    Box(
                        Modifier
                            .size(40.dp)
                            .border(1.dp, c.hairline, CircleShape)
                            .clip(CircleShape)
                            .clickable(onClick = onCall)
                            .semantics { contentDescription = "Call ${p.name}" }
                            .testTag("call-button"),
                        contentAlignment = Alignment.Center,
                    ) { Icon(HopIcons.Phone, null, Modifier.size(18.dp), tint = c.text) }
                }
            }
        }
        if (p.blocked) {
            Spacer(Modifier.height(Space.m))
            Text("You blocked this person. Their posts aren't stored or shown.", style = HopTheme.type.callout, color = c.secondary)
        }
    }
    Hairline()
}

/** Outer size of the profile photo, ring included. */
private val PROFILE_PHOTO = 88.dp

/** The profile photo, with a hairline ring. On my own profile a small camera badge says it can be changed. */
@Composable
private fun ProfilePhoto(p: Profile, sharedKey: String?, onChange: () -> Unit) {
    val c = HopTheme.colors
    Box(Modifier.size(PROFILE_PHOTO)) {
        Box(
            Modifier
                .fillMaxSize()
                .border(1.dp, c.hairline, CircleShape)
                .padding(4.dp)
                .clip(CircleShape)
                .then(if (p.isMe) Modifier.clickable(onClick = onChange).testTag("profile-avatar") else Modifier),
        ) {
            Avatar(p, PROFILE_PHOTO - 8.dp, Modifier.shared(sharedKey), contentDescription = if (p.isMe) "Change your photo" else p.name)
        }
        if (p.isMe) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(26.dp)
                    .background(c.background, CircleShape)
                    .border(1.dp, c.hairline, CircleShape)
                    .clip(CircleShape)
                    .clickable(onClick = onChange)
                    .semantics { contentDescription = "Change your photo" },
                contentAlignment = Alignment.Center,
            ) { Icon(HopIcons.Camera, null, Modifier.size(14.dp), tint = c.text) }
        }
    }
}

/** A count over its label, in one cell of the stats strip. */
@Composable
private fun StatCell(n: Int, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.clickable(remember { MutableInteractionSource() }, null, onClick = onClick).padding(vertical = 12.dp),
    ) {
        Text(Format.count(n, showZero = true), style = HopTheme.type.title.copy(fontFeatureSettings = "tnum"), color = HopTheme.colors.text)
        Text(label, style = HopTheme.type.caption, color = HopTheme.colors.secondary, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun ManageRow(text: String, tag: String, destructive: Boolean = false, onClick: () -> Unit) {
    val c = HopTheme.colors
    Text(
        text,
        style = HopTheme.type.body,
        color = if (destructive) c.danger else c.text,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp).testTag(tag),
    )
}

/** What the hops chip opens: the reach diagram with where this person sits, and why. */
@Composable
private fun ReachSheet(p: Profile, me: Profile, networkSize: Int, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val first = p.name.substringBefore(' ')
    HopSheet(onDismiss, tag = "hops-sheet") {
        Text(
            when {
                p.isMe -> "Your reach"
                p.hop == 1 -> "1 hop away"
                else -> "${p.hop} hops away"
            },
            style = HopTheme.type.title,
            color = c.text,
        )
        Spacer(Modifier.height(Space.l))
        ReachDiagram(
            centerSeed = me.avatarSeed,
            hop1 = me.followingCount,
            hop2 = networkSize,
            highlightHop = if (p.isMe) null else p.hop,
            highlightSeed = if (p.isMe) null else p.avatarSeed,
            diagramSize = 112.dp,
            caption = when {
                p.isMe -> "Your posts travel this far, phone to phone."
                p.hop == 1 -> "$first's posts come straight from their phone to yours."
                else -> "A friend's phone carries $first's posts to yours."
            },
        )
    }
}
