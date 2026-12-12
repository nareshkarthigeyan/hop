package social.hop.ui.discover

import social.hop.platform.DeviceWords
import social.hop.ui.tabSwipe
import social.hop.ui.Routes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.model.HopEvent
import social.hop.data.model.Post
import social.hop.data.model.Profile
import social.hop.data.model.SearchResults
import social.hop.ui.LocalNavigator
import social.hop.ui.common.PostListViewModel
import social.hop.ui.common.PostPager
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.common.rememberPostActions
import social.hop.ui.common.toggleFollow
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.EmptyState
import social.hop.ui.components.ErrorState
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopRefreshBox
import social.hop.ui.components.PersonRow
import social.hop.ui.components.PillButton
import social.hop.ui.components.ButtonStyle
import social.hop.ui.discover.graph.GraphRoutes
import social.hop.ui.components.PostRow
import social.hop.ui.components.ReachDiagram
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

data class Suggestion(val person: Profile, val via: List<Profile>)

data class DiscoverState(
    val me: Profile? = null,
    val networkSize: Int = 0,
    val suggestions: List<Suggestion> = emptyList(),
    // profile (#97): around you.
    val live: List<LiveCall> = emptyList(),
    /** Jams I can join: in my groups, and friends' personal Jams. */
    val jams: List<social.hop.data.model.LiveJam> = emptyList(),
    val friends: Int = 0,
    /** People put away from "People you may know"; kept on this device across restarts. */
    val dismissed: Set<String> = emptySet(),
    /** When "People you may know" was put away as a whole (epoch ms); 0 if never. */
    val peopleHiddenAt: Long = 0,
    val online: List<Profile> = emptyList(),
    val popular: List<PopularPost> = emptyList(),
    val photos: List<Post> = emptyList(),
    val groups: List<social.hop.data.PublicGroup> = emptyList(),
    val links: List<SharedLink> = emptyList(),
    val now: Long = 0,
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    val query: String = "",
    val results: SearchResults? = null,
    val searching: Boolean = false,
)

@OptIn(FlowPreview::class)
class DiscoverViewModel(
    container: AppContainer,
    initialQuery: String?,
    /** profile (#97): group calls running that I'm not in. */
    private val liveCalls: kotlinx.coroutines.flow.Flow<List<social.hop.call.OngoingGroupCall>> = container.calls.ongoingCalls,
    /** profile (#97): Jams I can join (the Jam lane provides them). */
    private val liveJams: kotlinx.coroutines.flow.Flow<List<social.hop.data.model.LiveJam>> = container.backend.liveJams(),
) : PostListViewModel(container) {
    private val _state = MutableStateFlow(DiscoverState(query = initialQuery.orEmpty()))
    val state = _state.asStateFlow()
    private val queries = MutableStateFlow(initialQuery.orEmpty())

    override fun pagers(): List<PostPager> = emptyList()

    override fun updateLocal(id: String, transform: (Post) -> Post) {
        _state.update { s ->
            s.copy(
                results = s.results?.let { r -> r.copy(posts = r.posts.map { if (it.id == id) transform(it) else it }) },
                popular = s.popular.map { if (it.post.id == id) it.copy(post = transform(it.post)) else it },
            )
        }
    }

    init {
        load()
        // profile (#97): calls in my groups, named by their group.
        viewModelScope.launch {
            liveCalls.collect { calls ->
                val names = if (calls.isEmpty()) emptyMap() else runCatching { backend.groups() }.getOrDefault(emptyList()).associate { it.id to it.name }
                _state.update { s -> s.copy(live = calls.mapNotNull { c -> names[c.groupId]?.let { LiveCall(c, it) } }) }
            }
        }
        viewModelScope.launch {
            liveJams.catch { emit(emptyList()) }.collect { j -> _state.update { it.copy(jams = j) } }
        }
        viewModelScope.launch {
            queries.debounce(220).distinctUntilChanged().collect { q -> search(q) }
        }
        // profile (#97): who I've put away lives in the local store, so it survives a restart.
        viewModelScope.launch {
            container.feedLocal.state.collect { s ->
                _state.update { it.copy(dismissed = s.peopleAway, peopleHiddenAt = s.peopleHiddenAt) }
            }
        }
        viewModelScope.launch {
            backend.events.filter { it is HopEvent.TimelineChanged || it is HopEvent.ProfilesChanged || it is HopEvent.GroupsChanged || it is HopEvent.StatusChanged }
                .debounce(400)
                .collect { load(silent = true) }
        }
    }

    fun load(silent: Boolean = false, refreshing: Boolean = false) {
        if (refreshing) _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            val t0 = System.currentTimeMillis()
            runCatching {
                val me = backend.me()
                val myFollowing = backend.following(me.feed).associateBy { it.feed }
                val people = backend.suggestions(30).map { p ->
                    val via = runCatching { backend.followers(p.feed) }.getOrDefault(emptyList()).filter { it.feed in myFollowing }
                    Suggestion(p, via)
                }
                val status = runCatching { backend.status() }.getOrNull()
                // profile (#97): around you. Each part on its own: one failing leaves the rest.
                val now = container.clock()
                val network = runCatching { backend.networkTimeline(120) }.getOrDefault(emptyList())
                val friendsPosts = runCatching { backend.friendsTimeline(120) }.getOrDefault(emptyList())
                val friendCount = runCatching { backend.friendsCount(me.feed) ?: backend.friends(me.feed).size }.getOrDefault(0)
                val around = DiscoverState(
                    friends = friendCount,
                    online = runCatching { backend.friendsOnline() }.getOrDefault(emptyList()),
                    // A pull-to-refresh moves the list on; a quiet reload leaves it as it is.
                    popular = runCatching { backend.popularWithFriends(3, refresh = refreshing) }.getOrDefault(emptyList()),
                    photos = AroundYou.networkPhotos(friendsPosts + network),
                    groups = runCatching { backend.publicGroups(8) }.getOrDefault(emptyList()),
                    links = AroundYou.sharedLinks(friendsPosts, now),
                    now = now,
                )
                Triple(me, people, status?.let { (it.feeds - me.followingCount - 1).coerceAtLeast(0) } ?: people.size) to around
            }.onSuccess { (base, around) ->
                val (me, people, network) = base
                if (refreshing) kotlinx.coroutines.delay((650 - (System.currentTimeMillis() - t0)).coerceAtLeast(0))
                _state.update {
                    it.copy(
                        me = me, suggestions = people, networkSize = network, loading = false, refreshing = false, error = null,
                        online = around.online, popular = around.popular, photos = around.photos, groups = around.groups,
                        links = around.links, now = around.now, friends = around.friends,
                    )
                }
            }.onFailure { e ->
                _state.update { it.copy(loading = false, refreshing = false, error = if (silent) it.error else e.friendly()) }
            }
        }
    }

    fun onQuery(q: String) {
        _state.update { it.copy(query = q, searching = q.isNotBlank()) }
        queries.value = q
    }

    private suspend fun search(q: String) {
        if (q.isBlank()) {
            _state.update { it.copy(results = null, searching = false) }
            return
        }
        runCatching { backend.search(q) }
            .onSuccess { r -> _state.update { if (it.query == q) it.copy(results = r, searching = false) else it } }
            .onFailure { e -> _state.update { it.copy(searching = false) }; container.toast(e.friendly()) }
    }

    /** profile (#97): join or ask to join a public group from Discover. */
    fun joinGroup(g: social.hop.data.PublicGroup) = viewModelScope.launch {
        runCatching { backend.joinGroupByLink(g.code) }
            .onSuccess { st ->
                _state.update { s -> s.copy(groups = s.groups.map { if (it.groupId == g.groupId) it.copy(state = st) else it }) }
                container.toast(if (st == social.hop.data.GroupJoinState.Member) "You're in ${g.name}" else "Asked to join ${g.name}")
            }
            .onFailure { e -> container.toast(e.friendly()) }
    }

    /** profile (#97): joins a Jam from Live now, or opens it when I'm already in. */
    fun joinJam(j: social.hop.data.model.LiveJam) {
        val m = container.jam
        if (m.jam.value?.room == j.id) m.expanded.value = true else m.join(j.chatId, j.inviteId)
    }

    /** profile (#97): puts a suggestion away, remembered on this device. */
    fun dismiss(p: Profile) = container.feedLocal.putPersonAway(p.feed)

    /**
     * profile (#97): puts "People you may know" away as a whole, with everyone it is showing, so the
     * section goes quiet for a week and comes back only on a face I have never put away.
     */
    fun hidePeople() {
        val s = _state.value
        container.feedLocal.hidePeopleSection(
            AroundYou.peopleToShow(s.suggestions, s.dismissed).map { it.person.feed },
            container.clock(),
        )
    }

    fun follow(p: Profile) = viewModelScope.toggleFollow(container, p) { f ->
        _state.update { s ->
            s.copy(
                suggestions = s.suggestions.map { it.copy(person = f(it.person)) },
                results = s.results?.let { r -> r.copy(people = r.people.map(f)) },
            )
        }
    }
}

@Composable
fun DiscoverScreen(initialQuery: String? = null, showBack: Boolean = false) {
    val vm = hopViewModel(key = "discover-${initialQuery ?: ""}") { DiscoverViewModel(it, initialQuery) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val actions = rememberPostActions(vm)
    val c = HopTheme.colors
    val joinCall = social.hop.ui.call.rememberGroupCallJoiner() // profile (#97)
    // profile (#97): search sits behind an icon in the header; a query (or the full-screen search) keeps it open.
    var searchOpen by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(showBack || !initialQuery.isNullOrBlank()) }
    // A tapped photo opens the photos as a feed, starting there.
    var feedAt by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val feedFrom = feedAt
    if (feedFrom != null) {
        social.hop.ui.profile.ProfileMediaFeed(
            title = "Photos from your network",
            state = social.hop.ui.common.PagedState(items = state.photos, loading = false, endReached = true),
            startKey = feedFrom,
            actions = actions,
            onBack = { feedAt = null },
            onRefresh = { vm.load(refreshing = true) },
            onLoadMore = {},
            onRetry = { vm.load() },
        )
        return
    }

    Column(Modifier.fillMaxSize().background(c.background)) {
        Column(Modifier.windowInsetsPadding(WindowInsets.statusBars)) {
            if (searchOpen) {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = Space.page, top = 8.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    HopIconButton(HopIcons.Back, if (showBack) "Back" else "Close search", {
                        if (showBack) nav.back() else { vm.onQuery(""); searchOpen = false }
                    })
                    SearchField(state.query, vm::onQuery, Modifier.weight(1f), autoFocus = !showBack && state.query.isEmpty())
                }
                Hairline()
            } else {
                AroundYouHeader(
                    me = state.me,
                    friends = state.friends,
                    online = state.online.size,
                    onSearch = { searchOpen = true },
                    onMe = { state.me?.let { nav.profile(it.feed) } },
                )
            }
        }
        val results = state.results
        // On the Explore tab (not the full-screen search) a sideways swipe moves to the next tab.
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().then(if (showBack) Modifier else Modifier.tabSwipe(Routes.DISCOVER))) {
        when {
            state.query.isNotBlank() -> SearchResultsList(state, results, actions, onPerson = { nav.profile(it.feed) }, onFollow = vm::follow)
            searchOpen -> EmptyState("Search around you", "People and posts within two hops of you: what ${DeviceWords.yourDevice} already holds.")
            state.loading -> CenteredLoader()
            state.error != null -> ErrorState(state.error!!, onRetry = { vm.load() })
            else -> MascotRefreshBox(refreshing = state.refreshing, onRefresh = { vm.load(refreshing = true) }) {
                AroundYouList(
                    state = state,
                    actions = actions,
                    onJoinCall = { joinCall(it.call) },
                    onJoinJam = vm::joinJam,
                    onJoinGroup = vm::joinGroup,
                    onFollow = vm::follow,
                    onDismiss = vm::dismiss,
                    onHidePeople = vm::hidePeople,
                    onPhoto = { feedAt = it.rowKey },
                )
            }
        }
        }
    }
}

/** profile (#97): the page itself. Every section hides when it has nothing, so there are never empty headings. */
@Composable
private fun AroundYouList(
    state: DiscoverState,
    actions: social.hop.ui.components.PostActions,
    onJoinCall: (LiveCall) -> Unit,
    onJoinJam: (social.hop.data.model.LiveJam) -> Unit,
    onJoinGroup: (social.hop.data.PublicGroup) -> Unit,
    onFollow: (Profile) -> Unit,
    onDismiss: (Profile) -> Unit,
    onHidePeople: () -> Unit,
    onPhoto: (Post) -> Unit,
) {
    val nav = LocalNavigator.current
    val people = AroundYou.peopleToShow(state.suggestions, state.dismissed)
    // profile (#97): the section goes when its last card does, and an X on the header puts it away.
    val showPeople = AroundYou.showPeople(people, state.peopleHiddenAt, state.now)
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val live = LiveNow.items(state.live, state.jams, state.me?.feed)
    val alsoOnline = LiveNow.stillOnline(state.online, live)
    var jamSheet by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    var jamChat by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf<String?>(null) }
    if (jamSheet) StartJamSheet(onDismiss = { jamSheet = false }, onChat = { jamSheet = false; jamChat = it })
    jamChat?.let { chat -> social.hop.ui.jam.JamStartSheet(chat) { jamChat = null } }
    val sections = listOf(
        live.isNotEmpty() || alsoOnline.isNotEmpty(), state.popular.isNotEmpty(), showPeople,
        state.photos.isNotEmpty(), state.groups.isNotEmpty(), state.links.isNotEmpty(),
    ).count { it }
    var step = 0
    LazyColumn(Modifier.fillMaxSize().testTag("discover-list"), state = list) {
        if (AroundYou.isSparse(state.friends, sections)) { // the mascot welcome, for a page with little on it
            item("looking-around") {
                LookingAround(
                    onInvite = { nav.go(Routes.INVITE) },
                    onJoinGroup = {
                        if (state.groups.isNotEmpty()) scope.launch { list.animateScrollToItem(list.layoutInfo.totalItemsCount - 1) }
                        else nav.go(Routes.joinGroup(""))
                    },
                )
            }
        }
        val sparse = AroundYou.isSparse(state.friends, sections)
        if (live.isNotEmpty() || alsoOnline.isNotEmpty() || !sparse) {
            val n = step++
            item("live-title") {
                AroundTitle("Live now", LiveNowCopy.subtitle(live.size, alsoOnline.size).takeIf { live.isNotEmpty() }, Modifier.entrance(n)) {
                    if (live.isNotEmpty()) StartJamButton({ jamSheet = true })
                }
            }
            item("live") {
                Box(Modifier.entrance(n)) {
                    if (live.isEmpty()) {
                        LiveEmpty(onStartJam = { jamSheet = true })
                    } else {
                        LiveCarousel(
                            live,
                            onOpen = { item ->
                                when (item) {
                                    is LiveItem.Call -> nav.go(Routes.group(item.live.call.groupId))
                                    is LiveItem.Jam ->
                                        when (item.jam.kind) {
                                            social.hop.data.model.LiveJamKind.Group -> nav.go(Routes.group(item.jam.chatId))
                                            social.hop.data.model.LiveJamKind.Chat -> nav.go(Routes.chat(item.jam.chatId))
                                            social.hop.data.model.LiveJamKind.Personal -> nav.profile(item.jam.host.feed)
                                        }
                                }
                            },
                            onJoin = { item ->
                                when (item) {
                                    is LiveItem.Call -> onJoinCall(item.live)
                                    is LiveItem.Jam -> onJoinJam(item.jam)
                                }
                            },
                        )
                    }
                }
            }
            if (alsoOnline.isNotEmpty()) item("online") { Box(Modifier.entrance(n)) { OnlineStrip(alsoOnline) { nav.profile(it.feed) } } }
        }
        if (state.popular.isNotEmpty()) {
            val n = step++
            item("popular-title") { AroundTitle("Popular with your friends", "What they liked and reposted this week.", Modifier.entrance(n)) }
            state.popular.forEachIndexed { i, p ->
                item("pop-" + p.post.id) {
                    Box(Modifier.entrance(n).animateItem()) {
                        if (i == 0) FeaturedPopular(p) { PostRow(p.post, actions, divider = false) }
                        else Column { PopularWhy(p); PostRow(p.post, actions) }
                    }
                }
            }
        }
        // profile (#97): header and cards are one item, so they come and go together. The item stays
        // in the list while it collapses, which is what makes the last card take the heading with it.
        run {
            val n = if (showPeople) step++ else step
            item("people") {
                val body = @Composable {
                    PeopleSection(
                        people = people,
                        index = n,
                        onPerson = { nav.profile(it.feed) },
                        onAdd = onFollow,
                        onDismiss = onDismiss,
                        onHide = onHidePeople,
                    )
                }
                if (HopTheme.reducedMotion) {
                    if (showPeople) body()
                } else {
                    androidx.compose.animation.AnimatedVisibility(visible = showPeople) { body() }
                }
            }
        }
        if (state.photos.isNotEmpty()) {
            val n = step++
            item("photos-title") { AroundTitle("Photos from your network", "Shared lately by friends and their friends.", Modifier.entrance(n)) }
            item("photos") { Box(Modifier.entrance(n)) { PhotoMosaic(state.photos, onPhoto) } }
        }
        if (state.links.isNotEmpty()) {
            val n = step++
            item("links-title") { AroundTitle("What friends are sharing", "Links from their posts this week.", Modifier.entrance(n)) }
            items(state.links, key = { "link-" + it.post.id }) { l ->
                Box(Modifier.entrance(n)) { SharedLinkRow(l, state.now) { actions.open(l.post) } }
            }
        }
        if (state.groups.isNotEmpty()) {
            val n = step++
            item("groups-title") { AroundTitle("Public groups", "Run by people around you. Ask, or join straight away.", Modifier.entrance(n)) }
            items(state.groups, key = { "grp-" + it.groupId }) { g ->
                Box(Modifier.entrance(n)) {
                    PublicGroupCard(
                        g,
                        onOpen = {
                            if (g.state == social.hop.data.GroupJoinState.Member) nav.go(Routes.group(g.groupId))
                            else nav.go(Routes.joinGroup(g.code))
                        },
                        onJoin = { onJoinGroup(g) },
                    )
                }
            }
        }
        if (state.friends > 0) {
            val n = step++
            item("graph-title") {
                AroundTitle("Your graph", "Everyone within two hops of you.", Modifier.entrance(n)) {
                    PillButton(
                        "Full screen",
                        onClick = { nav.go(GraphRoutes.PEOPLE_GRAPH) },
                        style = ButtonStyle.Outline,
                        small = true,
                        leading = HopIcons.People,
                        modifier = Modifier.testTag("open-people-graph"),
                    )
                }
            }
            item("graph") { DriftingGraph(Modifier.entrance(n).fillMaxWidth().height(460.dp).testTag("discover-graph")) }
        }
        item("end") { Spacer(Modifier.height(96.dp)) }
    }
}

/**
 * profile (#97): "People you may know", heading and cards together. The X puts the whole section
 * away; swiping the last card away empties [people] and collapses this block the same way.
 */
@Composable
private fun PeopleSection(
    people: List<Suggestion>,
    index: Int,
    onPerson: (Profile) -> Unit,
    onAdd: (Profile) -> Unit,
    onDismiss: (Profile) -> Unit,
    onHide: () -> Unit,
) {
    Column(Modifier.entrance(index).testTag("people-section")) {
        AroundTitle("People you may know", "Friends of your friends. Swipe a card up to put it away.") {
            HopIconButton(HopIcons.Close, "Hide People you may know", onHide, modifier = Modifier.testTag("people-hide"))
        }
        PeopleCarousel(people, onPerson = onPerson, onAdd = onAdd, onDismiss = onDismiss)
    }
}

private fun viaLine(via: List<Profile>): String? = when (via.size) {
    0 -> null
    1 -> "Friends with ${via[0].name}"
    2 -> "Friends with ${via[0].name} and ${via[1].name}"
    else -> "Friends with ${via[0].name} and ${via.size - 1} others you know"
}

@Composable
private fun SearchField(value: String, onValue: (String) -> Unit, modifier: Modifier = Modifier, autoFocus: Boolean = false) {
    val c = HopTheme.colors
    val focus = LocalFocusManager.current
    val requester = remember { androidx.compose.ui.focus.FocusRequester() }
    if (autoFocus) androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
    Row(
        modifier
            .height(40.dp)
            .background(c.raised, CircleShape)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(HopIcons.Search, null, Modifier.size(18.dp), tint = c.secondary)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text("Search people and posts", style = HopTheme.type.callout, color = c.tertiary)
            BasicTextField(
                value = value,
                onValueChange = onValue,
                singleLine = true,
                textStyle = HopTheme.type.callout.copy(color = c.text),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                modifier = Modifier.fillMaxWidth().focusRequester(requester).testTag("search-field"),
            )
        }
        if (value.isNotEmpty()) {
            Icon(
                HopIcons.Close, "Clear",
                Modifier.size(18.dp).clickable(remember { MutableInteractionSource() }, null) { onValue("") },
                tint = c.secondary,
            )
        }
    }
}

@Composable
private fun SearchResultsList(
    state: DiscoverState,
    results: SearchResults?,
    actions: social.hop.ui.components.PostActions,
    onPerson: (Profile) -> Unit,
    onFollow: (Profile) -> Unit,
) {
    val c = HopTheme.colors
    if (results == null) {
        CenteredLoader()
        return
    }
    if (results.people.isEmpty() && results.posts.isEmpty()) {
        EmptyState(
            "Nothing for “${state.query}”",
            "Search covers everyone within two hops of you: the posts and people ${DeviceWords.yourDevice} already holds.",
        )
        return
    }
    LazyColumn(Modifier.fillMaxSize().testTag("search-results")) {
        if (results.people.isNotEmpty()) {
            item("people") { SectionLabel("People") }
            items(results.people, key = { "p-" + it.feed }) { p ->
                PersonRow(p, onClick = { onPerson(p) }, onFollow = { onFollow(p) }, context = social.hop.util.Format.hops(p.hop)?.takeIf { p.hop != 0 })
            }
        }
        if (results.posts.isNotEmpty()) {
            item("posts") { SectionLabel("Posts") }
            items(results.posts, key = { "s-" + it.id }) { p -> PostRow(p, actions) }
        }
        item("end") { Spacer(Modifier.height(32.dp)) }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = HopTheme.type.section,
        color = HopTheme.colors.secondary,
        modifier = Modifier.padding(start = Space.page, end = Space.page, top = Space.xl, bottom = Space.s),
    )
}
