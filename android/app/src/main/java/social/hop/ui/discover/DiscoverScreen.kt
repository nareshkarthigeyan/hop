package social.hop.ui.discover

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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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
            queries.debounce(220).distinctUntilChanged().collect { q -> search(q) }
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
                val around = DiscoverState(
                    online = runCatching { backend.friendsOnline() }.getOrDefault(emptyList()),
                    popular = runCatching { backend.popularWithFriends(3) }.getOrDefault(emptyList()),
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
                        links = around.links, now = around.now,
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

    Column(Modifier.fillMaxSize().background(c.background)) {
        Column(Modifier.windowInsetsPadding(WindowInsets.statusBars)) {
            Row(Modifier.fillMaxWidth().padding(start = if (showBack) 4.dp else Space.page, end = Space.page, top = 8.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (showBack) HopIconButton(HopIcons.Back, "Back", nav::back)
                SearchField(state.query, vm::onQuery, Modifier.weight(1f))
            }
            Hairline()
        }
        val results = state.results
        // On the Explore tab (not the full-screen search) a sideways swipe moves to the next tab.
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().then(if (showBack) Modifier else Modifier.tabSwipe(Routes.DISCOVER))) {
        when {
            state.query.isNotBlank() -> SearchResultsList(state, results, actions, onPerson = { nav.profile(it.feed) }, onFollow = vm::follow)
            state.loading -> CenteredLoader()
            state.error != null -> ErrorState(state.error!!, onRetry = { vm.load() })
            else -> HopRefreshBox(refreshing = state.refreshing, onRefresh = { vm.load(refreshing = true) }) {
                LazyColumn(Modifier.fillMaxSize().testTag("discover-list")) {
                    // profile (#97): around you. Only friends and friends of friends, and each item says why.
                    if (state.live.isNotEmpty() || state.online.isNotEmpty()) {
                        item("live-title") { SectionTitle("Live now", LiveNowCopy.subtitle(state.live.size, state.online.size)) }
                        items(state.live, key = { "live-" + it.call.groupId }) { l ->
                            LiveCallRow(l, onOpen = { nav.go(social.hop.ui.Routes.group(l.call.groupId)) }, onJoin = { joinCall(l.call) })
                        }
                        if (state.online.isNotEmpty()) item("online") { OnlineRow(state.online) { nav.profile(it.feed) } }
                    }
                    if (state.popular.isNotEmpty()) {
                        item("popular-title") { SectionTitle("Popular with your friends", "What they liked and reposted this week.") }
                        items(state.popular, key = { "pop-" + it.post.id }) { p ->
                            Column(Modifier.animateItem()) {
                                PopularLabel(p)
                                PostRow(p.post, actions)
                            }
                        }
                    }
                    item("people-header") {
                        SectionTitle("People you may know", "Friends of your friends, most connected first.")
                    }
                    if (state.suggestions.isEmpty()) {
                        item("none") {
                            EmptyState(
                                "No one new nearby",
                                "When your friends make friends, they show up here.",
                                action = "Invite a friend",
                                onAction = { nav.go(social.hop.ui.Routes.INVITE) },
                            )
                        }
                    }
                    items(state.suggestions.take(6), key = { it.person.feed }) { s ->
                        PersonRow(
                            s.person,
                            onClick = { nav.profile(s.person.feed) },
                            onFollow = { vm.follow(s.person) },
                            context = viaLine(s.via),
                            modifier = Modifier.animateItem(),
                        )
                    }
                    if (state.photos.isNotEmpty()) {
                        item("photos-title") { SectionTitle("Photos from your network", "Shared lately by friends and their friends.") }
                        val rows = state.photos.chunked(3)
                        items(rows.size, key = { "photos-$it" }) { r ->
                            social.hop.ui.profile.PhotoGridRow(rows[r], social.hop.data.PhotoGridStyle.DEFAULT, onOpen = { actions.open(it) })
                        }
                    }
                    if (state.groups.isNotEmpty()) {
                        item("groups-title") { SectionTitle("Public groups", "Groups people around you run and opened up.") }
                        items(state.groups, key = { "grp-" + it.groupId }) { g ->
                            PublicGroupRow(
                                g,
                                onOpen = {
                                    if (g.state == social.hop.data.GroupJoinState.Member) nav.go(social.hop.ui.Routes.group(g.groupId))
                                    else nav.go(social.hop.ui.Routes.joinGroup(g.code))
                                },
                                onJoin = { vm.joinGroup(g) },
                            )
                        }
                    }
                    if (state.links.isNotEmpty()) {
                        item("links-title") { SectionTitle("What friends are sharing", "Links from their posts this week.") }
                        items(state.links, key = { "link-" + it.post.id }) { l ->
                            SharedLinkRow(l, state.now) { actions.open(l.post) }
                        }
                    }
                    item("graph-title") {
                        SectionTitle("Your graph", "Everyone within two hops of you.") {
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
                    item("graph") { social.hop.ui.discover.graph.InlinePeopleGraph(Modifier.fillMaxWidth().height(380.dp).testTag("discover-graph")) }
                    item("end") { Spacer(Modifier.height(96.dp)) }
                }
            }
        }
        }
    }
}

private fun viaLine(via: List<Profile>): String? = when (via.size) {
    0 -> null
    1 -> "Friends with ${via[0].name}"
    2 -> "Friends with ${via[0].name} and ${via[1].name}"
    else -> "Friends with ${via[0].name} and ${via.size - 1} others you know"
}

@Composable
private fun SearchField(value: String, onValue: (String) -> Unit, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val focus = LocalFocusManager.current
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
                modifier = Modifier.fillMaxWidth().testTag("search-field"),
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
            "Search covers everyone within two hops of you: the posts and people your phone already holds.",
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
        style = HopTheme.type.headline,
        color = HopTheme.colors.text,
        modifier = Modifier.padding(start = Space.page, end = Space.page, top = Space.l, bottom = Space.xs),
    )
}
