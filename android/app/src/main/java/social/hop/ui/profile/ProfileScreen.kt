package social.hop.ui.profile

import social.hop.ui.tabSwipe
import social.hop.ui.awaitSidewaysSwipe
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import kotlinx.coroutines.flow.first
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

/** The lists behind the tabs ([ProfileTabs]); the owner can put Media first ([ProfileLayout]). */
private const val POSTS_TAB = ProfileTabs.POSTS
private const val MEDIA_TAB = ProfileTabs.MEDIA

data class ProfileState(
    val profile: Profile? = null,
    val me: Profile? = null,
    /** People two hops from me (for the reach diagram). */
    val networkSize: Int = 0,
    val loading: Boolean = true,
    val error: String? = null,
    /** 0.6: their friends (mutual follows); null when this phone can't know. */
    val friendsCount: Int? = null,
    /** 0.6: when I last nudged them. */
    val lastNudge: Long? = null,
    /** 0.6: I declined their friend request (kept on this phone). */
    val declined: Boolean = false,
)

class ProfileViewModel(container: AppContainer, private val feedArg: String?) : PostListViewModel(container) {
    private val _state = MutableStateFlow(ProfileState())
    val state = _state.asStateFlow()
    private var feed: String? = feedArg

    /** Posts: everything but media (see [isProfilePost]); media has its own tab. */
    val posts = PostPager(viewModelScope) { l, b ->
        val f = requireFeed()
        loadFiltered(l, b, { n, before -> backend.postsBy(f, n, before) }) { it.isProfilePost() }
    }

    private val _archivedView = MutableStateFlow(false)
    /** My own profile only: the grid shows the photos I archived instead of the rest. */
    val archivedView = _archivedView.asStateFlow()

    private val _gridStyle = MutableStateFlow<PhotoGridStyle?>(null)
    /** Someone else's profile: the grid layout they chose (null until known, then their choice or the default). */
    val ownerGridStyle = _gridStyle.asStateFlow()
    private val _layout = MutableStateFlow(ProfileLayout())
    /** The owner's published layout (tab order, hidden tabs); for my own profile, mine. */
    val layout = _layout.asStateFlow()
    /** My own profile: the layout code I last published (null: none, or not read yet). */
    private var published: Int? = null
    /** My own profile: whether my layout was checked against what I published, once. */
    private var gridSynced = false

    private val _albums = MutableStateFlow<List<PhotoAlbum>>(emptyList())
    /** Their photo albums, shown as tabs above the grid. */
    val albums = _albums.asStateFlow()
    private val _album = MutableStateFlow<String?>(null)
    /** The album being shown; null shows every photo. */
    val album = _album.asStateFlow()
    private val _defaultAlbum = MutableStateFlow<String?>(null)
    /** The album this person chose for others to see first (null: all photos). */
    val defaultAlbum = _defaultAlbum.asStateFlow()
    /** Someone else's profile follows their default album until the viewer picks a page themselves. */
    private var viewerPicked = false
    /** The default album this screen switched to by itself (so it can follow a change of default). */
    private var appliedDefault: String? = null
    private val _choices = MutableStateFlow<List<Post>?>(null)
    /** My photos to choose from when making an album (null until loaded). */
    val choices = _choices.asStateFlow()

    /**
     * Their media (shared with the media flow, not quietly), for the grid. The archive view (mine only) lists
     * what I archived instead; the ordinary lists never include it.
     */
    val photos = PostPager(viewModelScope) { l, b ->
        val f = requireFeed()
        // Read once per load: a selection changing mid-scan must not mix two sources in one page.
        val album = _album.value
        if (_archivedView.value) {
            loadArchivePage(f, l, b) { n, before -> backend.archivedPosts(n, before) }
        } else {
            loadMediaPage(f, l, b) { n, before ->
                if (album != null) backend.albumPhotos(f, album, n, before) else backend.postsBy(f, n, before)
            }
        }
    }
    val replies = PostPager(viewModelScope) { l, b -> backend.repliesBy(requireFeed(), l, b) }
    val likes = PostPager(viewModelScope) { l, b -> backend.likesBy(requireFeed(), l, b) }

    // Same order as the tabs: Posts, Media, Replies, Likes.
    override fun pagers() = listOf(posts, photos, replies, likes)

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
                ProfileState(
                    profile = p,
                    me = me,
                    networkSize = network,
                    loading = false,
                    friendsCount = runCatching { backend.friendsCount(f) }.getOrNull(),
                    lastNudge = if (p.isMe) null else runCatching { backend.lastNudgeSent(f) }.getOrNull(),
                    declined = f in container.friendPrefs.declined.value,
                )
            }.onSuccess { s ->
                // Albums and the grid layout first, so a visitor's grid opens on the owner's album and layout.
                // On the first load the loader stays up until both are known: showing the default layout and
                // then switching made the Media tab jump.
                val first = _state.value.loading
                _state.value = if (first) s.copy(loading = true) else s
                syncAlbums()
                syncGridStyle(s.profile ?: return@onSuccess)
                if (first) _state.update { it.copy(loading = false) }
                posts.start() // the first tab
                wantedTabs.forEach { pagers()[it].start() }
                wantedTabs.clear()
            }.onFailure { e ->
                if (!silent) _state.update { it.copy(loading = false, error = e.friendly()) }
            }
        }
    }

    /** Tabs asked for before the profile was loaded; they start once it is. */
    private val wantedTabs = mutableSetOf<Int>()

    fun startTab(i: Int) {
        if (feed == null || _state.value.profile == null) wantedTabs += i else pagers()[i].start()
    }

    /** The list shown under tab [i]. */
    fun tabPager(i: Int): PostPager = pagers()[i]

    private fun refreshAlbums() {
        viewModelScope.launch { syncAlbums() }
    }

    /**
     * Reads their albums and default album. A failed read keeps what was shown (a blip must not hide the album pages
     * or reset the selection). A visitor follows the owner's default album whenever it becomes known or changes,
     * until they pick a page themselves.
     */
    private suspend fun syncAlbums() {
        val f = feed ?: return
        val list = runCatching { backend.photoAlbums(f) }.getOrNull()
        if (list != null) _albums.value = list
        val known = _albums.value
        runCatching { backend.defaultAlbum(f) }.onSuccess { d -> _defaultAlbum.value = d?.takeIf { n -> known.any { it.name == n } } }
        val visitor = _state.value.profile?.isMe == false
        val next = AlbumChoice.next(
            current = _album.value,
            albums = if (list != null) known.map { it.name } else null,
            default = _defaultAlbum.value,
            applied = appliedDefault,
            followDefault = visitor && !viewerPicked && !_archivedView.value,
        )
        if (visitor && !viewerPicked && next == _defaultAlbum.value) appliedDefault = next
        if (next != _album.value) {
            _album.value = next
            photos.retry()
        }
    }

    /**
     * Someone else's profile: reads the grid layout they published. Mine: publishes my layout once if what others
     * see differs from it (a layout chosen before the layout was shared).
     */
    private suspend fun syncGridStyle(p: Profile) {
        val read = runCatching { backend.profileGrid(p.feed) }
        if (!p.isMe) {
            val l = ProfileLayout.fromCode(read.getOrNull())
            _gridStyle.value = l.grid
            _layout.value = l
            return
        }
        read.onSuccess { code ->
            published = code
            _layout.value = ProfileLayout.fromCode(code)
        }
        if (gridSynced) return
        gridSynced = true
        val mine = runCatching { container.prefs.settings.first().photoGrid }.getOrDefault(container.photoGrid.value)
        read.onSuccess { code ->
            if (GridSync.needsPublish(code, mine)) {
                val next = ProfileLayout.withGrid(code, mine)
                runCatching { backend.setProfileGrid(next) }.onSuccess { published = next }
            }
        }
    }

    /** The viewer picked a page (All or an album). */
    fun selectAlbum(name: String?) {
        viewerPicked = true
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
                    container.toast(albumTitle(album)?.let { "Added to $it" } ?: if (album == null) "Removed from the album" else "Added to the album")
                }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }

    /** Loads my photos for the album maker. */
    fun loadChoices() {
        val f = feed ?: return
        _choices.value = null
        viewModelScope.launch {
            // Only media (shared with the media flow, not quietly) can go in albums: albums are pages of Media.
            _choices.value = runCatching { loadMediaPage(f, 60, null) { n, before -> backend.postsBy(f, n, before) } }.getOrDefault(emptyList())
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
                        container.toast(albumTitle(name)?.let { "Album “$it” created" } ?: "Album created")
                    } else {
                        container.toast(albumTitle(name)?.let { "Media you add to “$it” will show as an album" } ?: "An album shows once it has media in it")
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
                    if (_defaultAlbum.value == from) _defaultAlbum.value = to
                    refreshAlbums()
                    photos.retry()
                    container.toast(albumTitle(to)?.let { "Renamed to “$it”" } ?: "The album has no name now")
                }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }

    /** Makes [name] the album others see first on my profile, or all photos again when null. */
    fun setDefaultAlbum(name: String?) {
        viewModelScope.launch {
            runCatching { backend.setDefaultAlbum(name) }
                .onSuccess {
                    _defaultAlbum.value = name
                    container.toast(
                        when {
                            name == null -> "Others now see all your media first"
                            albumTitle(name) == null -> "Others now see this album first"
                            else -> "Others now see “$name” first"
                        },
                    )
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
                    container.toast("Album deleted. Its posts are still on your profile.")
                }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }

    /** My grid layout: kept on this phone and published, so others see my grid this way too. */
    fun setGridStyle(style: PhotoGridStyle) {
        viewModelScope.launch {
            container.prefs.setPhotoGrid(style)
            // The flags (tab order, hidden tabs) share the code: keep them.
            val next = ProfileLayout.withGrid(published, style)
            runCatching { backend.setProfileGrid(next) }
                .onSuccess { published = next }
                .onFailure { container.toast("Saved here. Others will see the new layout once Hop is running.") }
        }
    }

    /** My profile: Media before Posts, for me and everyone who opens it. */
    fun setMediaFirst(on: Boolean) = setLayoutFlag(ProfileLayout.MEDIA_FIRST, on) { it.copy(mediaFirst = on) }

    /** My profile: hide the Likes and Replies tabs from others (I still see them). */
    fun setHideActivity(on: Boolean) = setLayoutFlag(ProfileLayout.HIDE_ACTIVITY, on) { it.copy(hideActivity = on) }

    private fun setLayoutFlag(flag: Int, on: Boolean, change: (ProfileLayout) -> ProfileLayout) {
        val before = _layout.value
        _layout.value = change(before)
        viewModelScope.launch {
            val next = ProfileLayout.withFlag(published, container.photoGrid.value, flag, on)
            runCatching { backend.setProfileGrid(next) }
                .onSuccess { published = next }
                .onFailure { e ->
                    _layout.value = before
                    container.toast(e.friendly())
                }
        }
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
                    container.toast("Archived. Updated Hop apps hide it as they sync; anyone who already has it may still see it.")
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
                .onSuccess {
                    if (now) container.toast(social.hop.ui.common.friendToast(p))
                    load(silent = true)
                }
                .onFailure { e -> _state.update { it.copy(profile = p) }; container.toast(e.friendly()) }
        }
    }

    /** 0.6: hides their friend request on this phone. */
    fun declineRequest() {
        val p = _state.value.profile ?: return
        container.friendPrefs.decline(p.feed)
        _state.update { it.copy(declined = true) }
        container.toast("Request from ${p.name} declined. They aren't told.")
    }

    /** 0.6: nudges a friend (once an hour). */
    fun nudge() {
        val p = _state.value.profile ?: return
        viewModelScope.launch {
            runCatching { backend.nudge(p.feed) }
                .onSuccess { ts ->
                    _state.update { it.copy(lastNudge = ts) }
                    container.toast("You nudged ${p.name}")
                }
                .onFailure { e -> container.toast(e.friendly()) }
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
    // The tabs in the order the owner chose (Media first, Likes and Replies hidden from others): known before the
    // profile shows, so it opens on the right one. Until you pick a tab, the first one shows.
    val layout by vm.layout.collectAsStateWithLifecycle()
    val visibleTabs = remember(layout, state.profile?.isMe) { layout.tabs(isOwner = state.profile?.isMe != false) }
    var pickedTab by rememberSaveable { mutableStateOf<Int?>(null) }
    val tab = ProfileTabs.shown(pickedTab, visibleTabs)
    var profileOptions by remember { mutableStateOf(false) }
    val pager = vm.tabPager(tab)
    val pagedRaw by pager.state.collectAsStateWithLifecycle()
    // On a tab switch the collected state keeps the previous tab's list for a frame,
    // which would be drawn as a grid: only ever show posts with images there.
    val paged = remember(pagedRaw, tab) {
        if (tab == MEDIA_TAB) pagedRaw.copy(items = pagedRaw.items.filter { it.images.isNotEmpty() && !it.deleted }) else pagedRaw
    }
    val list = rememberLazyListState()
    val c = HopTheme.colors
    var blockConfirm by remember { mutableStateOf(false) }
    val haptics = rememberHaptics()
    val startCall = social.hop.ui.call.rememberCallStarter()
    val archivedView by vm.archivedView.collectAsStateWithLifecycle()
    val myGridStyle by social.hop.ui.common.LocalAppContainer.current.photoGrid.collectAsStateWithLifecycle()
    val ownerGridStyle by vm.ownerGridStyle.collectAsStateWithLifecycle()
    // My grid in my layout; anyone else's in the layout they chose.
    val gridStyle = if (state.profile?.isMe != false) myGridStyle else ownerGridStyle ?: PhotoGridStyle.DEFAULT
    val albums by vm.albums.collectAsStateWithLifecycle()
    val defaultAlbum by vm.defaultAlbum.collectAsStateWithLifecycle()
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
    // The tabs share one list (the header scrolls with every tab). Switching tabs while scrolled past the header
    // kept the old tab's scroll position, so the new tab opened somewhere in its middle or clamped at its end.
    // Start it at its top instead, right under the pinned tab row.
    var shownTab by remember { mutableIntStateOf(tab) }
    androidx.compose.runtime.LaunchedEffect(tab) {
        if (tab != shownTab) {
            shownTab = tab
            if (list.firstVisibleItemIndex >= 1) list.scrollToItem(1)
        }
    }

    // Swiping onto the Profile tab opens Posts; the bar opens the tab you last picked here.
    val swipeState = social.hop.ui.common.LocalAppContainer.current.tabSwipe
    androidx.compose.runtime.LaunchedEffect(isTab) {
        if (isTab) {
            swipeState.profileTab.collect { t ->
                if (t != null) {
                    // [t] is a position in the tab row: 0 is whichever tab comes first.
                    pickedTab = if (t == 0) null else visibleTabs.getOrNull(t)
                    swipeState.profileTab.value = null
                }
            }
        }
    }
    // A tapped grid tile opens the media as a feed, starting at that tile (its row key; null: the grid shows).
    var feedAt by rememberSaveable { mutableStateOf<String?>(null) }
    val mediaState by vm.photos.state.collectAsStateWithLifecycle()
    val feedFrom = feedAt
    if (feedFrom != null && state.profile != null) {
        ProfileMediaFeed(
            title = if (archivedView) "Archived" else state.profile?.name,
            state = mediaState,
            startKey = feedFrom,
            actions = actions,
            onBack = { feedAt = null },
            onRefresh = vm.photos::refresh,
            onLoadMore = vm.photos::loadMore,
            onRetry = vm.photos::retry,
        )
    } else Column(Modifier.fillMaxSize().background(c.background).then(if (isTab) Modifier.tabSwipe(Routes.ME) else Modifier)) {
        val p = state.profile
        HopTopBar(
            title = if (list.firstVisibleItemIndex > 0) p?.name else null,
            onBack = if (isTab) null else nav::back,
            showDivider = list.firstVisibleItemIndex > 0,
            actions = {
                if (p?.isMe == true) {
                    HopIconButton(HopIcons.PersonAdd, "Invite a friend", { nav.go(Routes.INVITE) }, modifier = Modifier.testTag("profile-invite"))
                    HopIconButton(HopIcons.More, "Profile options", { profileOptions = true }, modifier = Modifier.testTag("profile-options"))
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
        // Media are pages: All first, then one per album. Swipe the grid sideways to move between them.
        val pageNames = remember(albums) { listOf<String?>(null) + albums.map { it.name } }
        val pageIndex = pageNames.indexOf(album).coerceAtLeast(0)
        val swipePages = tab == MEDIA_TAB && !archivedView && albums.isNotEmpty()
        val pages = androidx.compose.runtime.rememberUpdatedState(pageIndex to pageNames)
        // Sideways drags move between album pages. Past the first or last page the drag is left alone, so
        // the tab swipe (Messages before Profile) takes it, as the Home pager does past Network.
        val swipe = if (swipePages) {
            Modifier.pointerInput(Unit) {
                val threshold = 72.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val forward = awaitSidewaysSwipe(down.id, viewConfiguration.touchSlop, threshold, wants = { fwd ->
                        val (i, names) = pages.value
                        if (fwd) i < names.lastIndex else i > 0
                    }) ?: return@awaitEachGesture
                    val (i, names) = pages.value
                    val to = (if (forward) i + 1 else i - 1).coerceIn(0, names.lastIndex)
                    if (to != i) {
                        haptics.select()
                        vm.selectAlbum(names[to])
                    }
                }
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
                // Room under the last row (and the loader) so neither sits on the bottom edge.
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = if (tab == MEDIA_TAB) 96.dp else 24.dp),
                onLoadMore = pager::loadMore,
                onRetry = pager::retry,
                listState = list,
                testTag = "profile-list",
                gridColumns = if (tab == MEDIA_TAB) gridStyle.columns else 0,
                gridRow = { row ->
                    PhotoGridRow(
                        row, gridStyle,
                        onOpen = { feedAt = it.rowKey },
                        onManage = if (p.isMe) ({ post -> manage = post }) else null,
                        onLike = if (archivedView) null else actions.like,
                    )
                },
                header = {
                    item("header") {
                        androidx.compose.foundation.layout.Column {
                            ProfileHeader(
                                p = p,
                                me = state.me,
                                networkSize = state.networkSize,
                                sharedKey = sharedKey,
                                onFollow = { haptics.tick(); vm.toggleFollow() },
                                onMessage = { nav.chat(p.feed) },
                                onCall = { startCall(p, false) },
                                onEdit = { nav.go(Routes.EDIT_PROFILE) },
                                friends = FriendsInfo(state.friendsCount, state.lastNudge, state.declined),
                                onFriends = { nav.go(Routes.friends(p.feed)) },
                                onDecline = { haptics.select(); vm.declineRequest() },
                                onNudge = vm::nudge,
                            )
                            // jam (#92): they're in a Jam I can see (theirs or a friend's), with Join.
                            if (!p.isMe) social.hop.ui.jam.FriendJamBar(listOf(p.feed), divider = false)
                        }
                    }
                    stickyHeader("tabs") {
                        HopTabs(
                            visibleTabs.map { ProfileTabs.TITLES[it] },
                            visibleTabs.indexOf(tab).coerceAtLeast(0),
                            onSelect = { i ->
                                haptics.select()
                                if (isTab) swipeState.pick(Routes.ME, i)
                                pickedTab = visibleTabs[i]
                                vm.startTab(visibleTabs[i])
                            },
                        )
                    }
                    if (swipePages) {
                        // The album's name shows only on an album page; "All" has no title. Dots show how many pages there are.
                        item("album-page") { AlbumPageHeader(pages = pageNames.size, index = pageIndex, title = album) }
                    }
                    // Media tools (layout, share, albums, archive) are for your own profile only.
                    if (tab == MEDIA_TAB && p.isMe) {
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
                                    var albumMenu by remember { mutableStateOf(false) }
                                    val isFirst = album == defaultAlbum
                                    Box {
                                        Row(
                                            Modifier.clickable { haptics.select(); albumMenu = true }.padding(vertical = 12.dp, horizontal = 8.dp).testTag("album-menu"),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text("Album", style = HopTheme.type.label, color = c.secondary)
                                            Icon(HopIcons.Chevron, null, Modifier.padding(start = 4.dp).size(14.dp).rotate(90f), tint = c.secondary)
                                        }
                                        HopMenu(albumMenu, { albumMenu = false }) {
                                            HopMenuItem(if (isFirst) "Shown first to others" else "Show first to others", if (isFirst) HopIcons.Check else null) {
                                                albumMenu = false
                                                vm.setDefaultAlbum(if (isFirst) null else album)
                                            }
                                            HopMenuItem("Rename", null) { albumMenu = false; renameAlbum = true }
                                            HopMenuItem("Delete album", null, destructive = true) { albumMenu = false; deleteAlbumConfirm = true }
                                        }
                                    }
                                }
                                if (p.isMe && !archivedView) {
                                    Text(
                                        "Share media", style = HopTheme.type.label, color = c.accent,
                                        modifier = Modifier.clickable { haptics.select(); nav.go(Routes.NEW_PHOTO) }.padding(vertical = 12.dp, horizontal = 8.dp).testTag("new-photo"),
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
                                        if (archivedView) "Back to media" else "Archived",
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
                            MEDIA_TAB -> if (archivedView) "Nothing archived" else "No media yet"
                            POSTS_TAB -> "No posts yet"
                            2 -> "No replies yet"
                            else -> "No likes yet"
                        },
                        body = when (tab) {
                            MEDIA_TAB -> when {
                                archivedView -> "Posts you archive wait here. Updated Hop apps hide them from your profile; older apps, and copies people already have, may still show them."
                                p.isMe -> "What you share as media shows up here as a grid. Posts with pictures, and media shared quietly, stay under Posts."
                                else -> "$who shared any media that has reached your phone."
                            }
                            POSTS_TAB -> if (p.isMe) "Your first post will travel to your followers the next time their phones meet yours." else "$who posted anything that has reached your phone."
                            2 -> "$who replied to anyone yet."
                            else -> "$who liked anything yet."
                        },
                        action = if (tab == MEDIA_TAB && p.isMe && !archivedView) "Share media" else null,
                        onAction = if (tab == MEDIA_TAB && p.isMe && !archivedView) ({ nav.go(Routes.NEW_PHOTO) }) else null,
                    )
                },
            ) }
        }
    }

    if (profileOptions) {
        ProfileOptionsSheet(
            layout = layout,
            onDismiss = { profileOptions = false },
            onMediaFirst = { haptics.select(); vm.setMediaFirst(it) },
            onHideActivity = { haptics.select(); vm.setHideActivity(it) },
        )
    }
    manage?.let { post ->
        HopSheet({ manage = null }, tag = "photo-manage") {
            Text(if (archivedView) "Archived post" else "Your post", style = HopTheme.type.title, color = c.text)
            Spacer(Modifier.height(Space.m))
            // Albums hold posts shared as media; a text post with pictures can't go in one.
            if (!archivedView && post.isPhoto) {
                ManageRow(
                    when {
                        post.album == null -> "Add to album"
                        albumTitle(post.album) == null -> "Change album"
                        else -> "Album: ${post.album}"
                    },
                    "album-photo",
                ) { manage = null; pickAlbumFor = post }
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
        AlbumNameDialog("New album", null, "Next", onDismiss = { newAlbum = false }) { name ->
            newAlbum = false
            chooseFor = name ?: nextUnnamedAlbum(albums.map { it.name })
            vm.loadChoices()
        }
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
        AlbumNameDialog("New album", null, "Add", onDismiss = { newAlbumFor = null }) { name ->
            newAlbumFor = null
            vm.setAlbum(post, name ?: nextUnnamedAlbum(albums.map { it.name }))
        }
    }
    if (renameAlbum && album != null) {
        AlbumNameDialog("Rename album", album, "Rename", onDismiss = { renameAlbum = false }) { name ->
            renameAlbum = false
            val from = album.orEmpty()
            // Clearing the name gives the album a numbered internal one (unless it had none already).
            val to = name ?: if (isUnnamedAlbum(from)) from else nextUnnamedAlbum(albums.map { it.name })
            if (to != from) vm.renameAlbum(from, to)
        }
    }
    if (deleteAlbumConfirm && album != null) {
        AlertDialog(
            onDismissRequest = { deleteAlbumConfirm = false },
            containerColor = c.surface,
            title = { Text(albumTitle(album)?.let { "Delete “$it”?" } ?: "Delete this album?", style = HopTheme.type.title, color = c.text) },
            text = { Text("The album tab goes away. Its posts stay on your profile.", style = HopTheme.type.callout, color = c.secondary) },
            confirmButton = { TextButton(onClick = { deleteAlbumConfirm = false; vm.deleteAlbum(album.orEmpty()) }) { Text("Delete album", color = c.danger, style = HopTheme.type.label) } },
            dismissButton = { TextButton(onClick = { deleteAlbumConfirm = false }) { Text("Cancel", color = c.text, style = HopTheme.type.label) } },
        )
    }
    deleteConfirm?.let { post ->
        AlertDialog(
            onDismissRequest = { deleteConfirm = null },
            containerColor = c.surface,
            title = { Text("Delete this post?", style = HopTheme.type.title, color = c.text) },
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
    onEdit: () -> Unit,
    friends: FriendsInfo,
    onFriends: () -> Unit,
    onDecline: () -> Unit,
    onNudge: () -> Unit,
) {
    val friendState = social.hop.data.FriendRules.state(p, if (friends.declined) setOf(p.feed) else emptySet())
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    var reachSheet by remember { mutableStateOf(false) }
    if (reachSheet && me != null) ReachSheet(p, me, networkSize, onDismiss = { reachSheet = false })
    Column(Modifier.fillMaxWidth()) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.page).padding(top = 8.dp, bottom = Space.l)) {
        Row(verticalAlignment = Alignment.Top) {
            Avatar(p, 80.dp, Modifier.shared(sharedKey), contentDescription = p.name)
            Spacer(Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.padding(top = 8.dp)) {
                when {
                    p.isMe -> PillButton("Edit profile", onEdit, style = ButtonStyle.Outline, small = true, modifier = Modifier.testTag("edit-profile"))
                    p.blocked -> Unit
                    else -> {
                        if (p.reachable) {
                            Box(
                                Modifier
                                    .size(36.dp)
                                    .border(1.dp, c.hairline, CircleShape)
                                    .clip(CircleShape)
                                    .clickable(onClick = onCall)
                                    .semantics { contentDescription = "Call ${p.name}" }
                                    .testTag("call-button"),
                                contentAlignment = Alignment.Center,
                            ) { Icon(HopIcons.Phone, null, Modifier.size(18.dp), tint = c.text) }
                            PillButton("Message", onMessage, style = ButtonStyle.Outline, small = true, modifier = Modifier.testTag("message-button"))
                        }
                        if (friendState == social.hop.data.FriendState.Incoming) {
                            PillButton("Decline", onDecline, style = ButtonStyle.Outline, small = true, modifier = Modifier.testTag("decline-button"))
                        }
                        FollowButton(p.iFollow, onFollow, followsYou = p.followsMe, name = p.name, declined = friends.declined, modifier = Modifier.testTag("follow-button"))
                    }
                }
            }
        }
        Spacer(Modifier.height(Space.m))
        Row {
            Text(p.name, style = HopTheme.type.title, color = c.text, modifier = Modifier.weight(1f, fill = false).alignByBaseline())
            social.hop.ui.karma.FeedKarmaPill(p.feed, p.isMe, Modifier.padding(start = 8.dp).alignByBaseline(), exact = true, large = true)
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
            Text("@${p.handle}", style = HopTheme.type.callout, color = c.secondary)
            if (friendState == social.hop.data.FriendState.Incoming) {
                Spacer(Modifier.width(8.dp))
                Text(
                    "Wants to be friends",
                    style = HopTheme.type.caption.copy(fontWeight = FontWeight.Medium),
                    color = c.secondary,
                    modifier = Modifier.background(c.raised, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        if (p.displayName != null && p.displayName != p.generatedName) {
            Text("Also known as ${p.generatedName}", style = HopTheme.type.caption, color = c.tertiary, modifier = Modifier.padding(top = 2.dp))
        }
        p.bio?.let {
            Spacer(Modifier.height(Space.m))
            Text(it, style = HopTheme.type.body, color = c.text)
        }
        Spacer(Modifier.height(Space.m))
        val canNudge = friendState == social.hop.data.FriendState.Friends && !p.blocked
        val nudgeWait = if (canNudge) rememberNudgeWait(friends.lastNudge) else 0L
        Row(horizontalArrangement = Arrangement.spacedBy(Space.l), verticalAlignment = Alignment.CenterVertically) {
            // 0.6: friends (mutual follows) replace following and followers.
            friends.count?.let { n -> Count(n, if (n == 1) "friend" else "friends", onFriends) }
            if (canNudge) NudgeButton(p.name, nudgeWait, onNudge)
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
        }
        social.hop.data.NudgeRules.waitText(nudgeWait)?.let {
            Text(it, style = HopTheme.type.caption, color = c.tertiary, modifier = Modifier.padding(top = Space.xs).testTag("nudge-wait"))
        }
        if (p.blocked) {
            Spacer(Modifier.height(Space.m))
            Text("You blocked this person. Their posts aren't stored or shown.", style = HopTheme.type.callout, color = c.secondary)
        }
    }
    Hairline()
    }
}

/** 0.6: the friends line of a profile header. */
data class FriendsInfo(val count: Int?, val lastNudge: Long?, val declined: Boolean)

@Composable
private fun Count(n: Int, label: String, onClick: () -> Unit) {
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = HopTheme.colors.text, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")) {
                append(Format.count(n, showZero = true))
            }
            append(" $label")
        },
        style = HopTheme.type.callout,
        color = HopTheme.colors.secondary,
        modifier = Modifier.clickable(remember { MutableInteractionSource() }, null, onClick = onClick).padding(vertical = 4.dp),
    )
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
