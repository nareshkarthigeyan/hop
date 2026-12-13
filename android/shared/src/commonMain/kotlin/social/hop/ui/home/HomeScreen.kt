package social.hop.ui.home

import social.hop.platform.DeviceWords
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.tabSwipe
import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import social.hop.ui.components.Hairline
import social.hop.ui.theme.Space
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.model.HopEvent
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.common.PostList
import social.hop.ui.common.PostListViewModel
import social.hop.ui.common.PostPager
import social.hop.ui.common.hopViewModel
import social.hop.ui.common.rememberPostActions
import social.hop.ui.components.EmptyState
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopMark
import social.hop.ui.components.HopTopBar
import social.hop.ui.theme.HopTheme
import social.hop.util.rememberHaptics

/** Why nothing may be arriving right now; null when at least one peer is connected. */
enum class Reach { Offline, Alone, Waiting }

class HomeViewModel(container: AppContainer) : PostListViewModel(container) {
    /** Everything, posts or photos (Home's dropdown). */
    val filter = container.prefs.settings.map { it.feedFilter }.stateIn(viewModelScope, SharingStarted.Eagerly, social.hop.data.FeedFilter.Everything)
    /**
     * The filter each tab's rows were last loaded with; null before its first load. A tab reloads
     * only when the chosen filter differs from what it shows, never because the saved filter
     * arrived after the first page (which then already used it).
     */
    private var followingFilter: social.hop.data.FeedFilter? = null
    val following = PostPager(viewModelScope) { limit, before ->
        val f = filter.value
        followingFilter = f
        // 0.6: me, friends, and people I asked (their posts show while the request waits).
        social.hop.ui.common.loadFiltered(limit, before, { n, b -> backend.friendsTimeline(n, b) }, f::keep)
    }
    // profile (#97): Home is friends only. Friends of friends live in Discover, "around you".

    fun setFilter(f: social.hop.data.FeedFilter) {
        if (f == filter.value) return
        viewModelScope.launch { container.prefs.setFeedFilter(f) }
    }
    val justPosted = container.justPosted
    private val _reach = MutableStateFlow<Reach?>(null)
    val reach = _reach.asStateFlow()
    private val _ownFeed = MutableStateFlow(social.hop.data.OwnFeed.OK)
    /** My backup words were restored on another device and my feed went apart (see [OwnFeedBanner]). */
    val ownFeed = _ownFeed.asStateFlow()

    fun refetchOwnFeed() {
        viewModelScope.launch {
            runCatching { backend.refetchOwnFeed() }
                .onFailure { container.toast(it.message ?: "Couldn't get your feed back") }
            updateOwnFeed()
        }
    }

    private suspend fun updateOwnFeed() {
        runCatching { backend.ownFeed() }.onSuccess { _ownFeed.value = it }
    }
    /** How many people I've added (friends and requests I sent); null until read. For the empty feed's words. */
    private val _following = MutableStateFlow<Int?>(null)
    val followingCount = _following.asStateFlow()
    private val shownAt = container.clock()

    override fun pagers() = listOf(following)

    init {
        // Reload whenever the filter changes, including when the saved one arrives after the
        // first page was fetched with the default.
        viewModelScope.launch {
            filter.collect { f ->
                followingFilter?.let { if (it != f) following.retry() }
            }
        }
        following.start()
        viewModelScope.launch { updateFollowing() }
        viewModelScope.launch {
            backend.events.filter { it is HopEvent.TimelineChanged || it is HopEvent.ProfilesChanged || it is HopEvent.ImageReady }.collect {
                following.reloadSilently()
                if (it !is HopEvent.ImageReady) updateFollowing()
            }
        }
        if (!container.isDemo) {
            viewModelScope.launch { backend.events.filter { it is HopEvent.StatusChanged }.collect { updateReach() } }
            viewModelScope.launch {
                while (true) {
                    updateReach()
                    delay(if (container.clock() - shownAt < 60_000) 3_000 else 15_000)
                }
            }
        }
    }

    private suspend fun updateReach() {
        updateOwnFeed()
        val status = runCatching { backend.status() }.getOrNull() ?: return
        val following = updateFollowing() ?: 0
        val elapsed = container.clock() - shownAt
        // The OS knows about airplane mode / no signal immediately; the node's own view
        // (relay connection, peers) only notices once connections time out.
        val noNetwork = container.context?.let { !social.hop.platform.hasNetwork(it) } ?: false
        _reach.value = when {
            noNetwork -> Reach.Offline
            status.peers > 0 -> null
            !status.online && elapsed > OFFLINE_GRACE_MS -> Reach.Offline
            following == 0 -> Reach.Alone
            elapsed > WAITING_GRACE_MS -> Reach.Waiting
            else -> null
        }
    }

    private suspend fun updateFollowing(): Int? =
        runCatching { backend.me().followingCount }.getOrNull()?.also { _following.value = it }

    private companion object {
        /** Give the node a moment to reach its relay before calling the phone offline. */
        const val OFFLINE_GRACE_MS = 10_000L
        /** Dialing friends through discovery can take a while on a cold start. */
        const val WAITING_GRACE_MS = 25_000L
    }

    fun trailFinished() {
        container.justPosted.value = null
    }
}

@Composable
fun HomeScreen() {
    val vm = hopViewModel { HomeViewModel(it) }
    val nav = LocalNavigator.current
    val haptics = rememberHaptics()
    val actions = rememberPostActions(vm)
    val scope = rememberCoroutineScope()
    val following by vm.following.state.collectAsStateWithLifecycle()
    val justPosted by vm.justPosted.collectAsStateWithLifecycle()
    val followingList = rememberLazyListState()
    val reach by vm.reach.collectAsStateWithLifecycle()
    val followingCount by vm.followingCount.collectAsStateWithLifecycle()
    val starter = hopViewModel { StarterViewModel(it) }

    // Your new post lands at the top: scroll there once it's in the list (a list
    // keeps its anchor item in view when rows are inserted above it).
    val postedInList = justPosted != null && following.items.any { it.id == justPosted }
    LaunchedEffect(justPosted, postedInList) {
        if (justPosted != null) {
            followingList.animateScrollToItem(0)
        }
    }

    // The computer's rail already carries the mark, the Jam and the tab's name, so Home's bar
    // would only repeat them: the filter moves to a slim row over the feed instead (docs/DESKTOP.md).
    val desktop = social.hop.ui.LocalRootFrame.current == social.hop.ui.RootFrame.Desktop
    Column(Modifier.fillMaxSize().background(HopTheme.colors.background)) {
        if (!desktop) {
            HopTopBar(
                showDivider = false,
                // The mark sits in the middle of the bar. Inviting a friend lives on your profile's bar.
                centered = true,
                titleContent = { HopMark(size = 26.dp) },
                actions = {
                    // jam (#92): a Jam of my own, for friends to drop into.
                    var personal by remember { mutableStateOf(false) }
                    HopIconButton(HopIcons.Jam, "Start a Jam", { haptics.tick(); personal = true }, Modifier.testTag("home-jam"))
                    if (personal) social.hop.ui.jam.JamPersonalSheet(onDismiss = { personal = false })
                    FeedFilterMenu(vm)
                },
            )
        }
        social.hop.ui.update.UpdateCard()
        social.hop.ui.update.WhatsNewDialog()
        // A phone can keep Hop alive for days: look for updates again when Home comes back.
        val updates = social.hop.ui.common.LocalAppContainer.current.updates
        androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
            if (social.hop.Edition.updater) updates.checkIfDue()
            onPauseOrDispose { }
        }
        val ownFeed by vm.ownFeed.collectAsStateWithLifecycle()
        AnimatedVisibility(visible = ownFeed != social.hop.data.OwnFeed.OK) {
            OwnFeedBanner(ownFeed, onRefetch = vm::refetchOwnFeed)
        }
        AnimatedVisibility(visible = reach != null && ownFeed == social.hop.data.OwnFeed.OK) {
            reach?.let { ReachBanner(it, onInvite = { nav.go(Routes.INVITE) }) }
        }
        social.hop.ui.profile.BirthdayBanner() // profile: birthdays today (#101)
        social.hop.ui.jam.ContinueJamHome() // jam (#116): continue what another app is playing
        if (desktop) {
            // Slim and always there, the way a desktop app keeps a list's filter in view.
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.xs).testTag("home-filter-row"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FeedFilterMenu(vm)
            }
            Hairline()
        }
        // Home has one page now: a swipe or a tap that names a page has nothing to switch.
        val swipe = LocalAppContainer.current.tabSwipe
        LaunchedEffect(Unit) {
            swipe.homePage.collect { p ->
                if (p != null) swipe.homePage.value = null
            }
        }
        Box(Modifier.weight(1f).tabSwipe(Routes.HOME)) {
                Box(Modifier.fillMaxSize().clipToBounds()) {
                    PostList(
                        state = following,
                        actions = actions,
                        onRefresh = vm.following::refresh,
                        onLoadMore = vm.following::loadMore,
                        onRetry = vm.following::retry,
                        listState = followingList,
                        justPosted = justPosted,
                        onTrailFinished = vm::trailFinished,
                        testTag = "home-following",
                        fold = true,
                        // The starter checklist (or the backup card) scrolls with the posts.
                        // Never zero height: a list whose first item has no height counts its first post as
                        // the top (index 1). A card arriving in the header then lands above the screen, and
                        // the first pull scrolls back to it instead of refreshing (#79).
                        header = {
                            item("starter", contentType = "starter") {
                                Column(Modifier.fillMaxWidth().heightIn(min = 1.dp)) {
                                    // jam (#92): friends in a Jam now, with Join.
                                    social.hop.ui.jam.FriendJamsHome()
                                    StarterArea(starter)
                                }
                            }
                        },
                        empty = {
                            val copy = HomeEmpty.friends(followingCount, reach)
                            val onAction: (() -> Unit)? = when (copy.action) {
                                EmptyAction.FindPeople -> ({ nav.tab(Routes.DISCOVER) })
                                EmptyAction.Post -> ({ nav.compose() })
                                null -> null
                            }
                            EmptyState(
                                title = copy.title,
                                body = copy.body,
                                action = copy.action?.label,
                                onAction = onAction,
                                modifier = Modifier.testTag("home-empty"),
                            )
                        },
                    )
                }
            ComposeFab(
                onClick = { haptics.tick(); nav.compose() },
                modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp),
            )
            social.hop.ui.profile.BirthdayConfetti() // profile: my birthday, once a year
        }
    }
}

@Composable
fun ComposeFab(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Box(
        modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(c.accent)
            .semantics { contentDescription = "New post" }
            .testTag("compose-fab")
            .clickable(remember { MutableInteractionSource() }, ripple(color = c.onAccent), onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(HopIcons.Pen, null, Modifier.size(24.dp), tint = c.onAccent)
    }
}

/**
 * My backup words were restored on another device instead of linking it, and the two copies of
 * my feed went apart: friends keep one, so posts from here reach no one. One tap takes back the
 * copy friends hold.
 */
@Composable
fun OwnFeedBanner(state: social.hop.data.OwnFeed, onRefetch: () -> Unit) {
    val c = HopTheme.colors
    var asking by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(c.surface)
            .padding(horizontal = Space.page, vertical = Space.m)
            .testTag("own-feed-banner"),
    ) {
        if (state == social.hop.data.OwnFeed.REFETCHING) {
            Text("Getting your posts back from friends…", style = HopTheme.type.label, color = c.text)
            Text("You can post again as soon as they're here.", style = HopTheme.type.caption, color = c.secondary)
        } else {
            Text("Your posts aren't reaching anyone", style = HopTheme.type.label, color = c.text)
            Text(
                "Your account was also set up on another device with your backup words, and friends are keeping that copy. Take it back here to post again.",
                style = HopTheme.type.caption, color = c.secondary,
            )
            Text(
                "Fix it",
                style = HopTheme.type.label,
                color = c.accentText,
                modifier = Modifier.padding(top = Space.xs).clickable { asking = true }.padding(vertical = Space.xs).testTag("own-feed-fix"),
            )
        }
    }
    Hairline()
    if (asking) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { asking = false },
            containerColor = c.surface,
            title = { Text("Take back your posts from friends?", style = HopTheme.type.title, color = c.text) },
            text = {
                Text(
                    "${DeviceWords.thisDeviceCap} gets the copy of your posts your friends hold. Posts made here that never reached them are dropped; your chats stay. Afterwards, sign out of Hop on the other device and link it from Settings → Devices instead, or this happens again.",
                    style = HopTheme.type.callout, color = c.secondary,
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = { asking = false; onRefetch() },
                    modifier = Modifier.testTag("own-feed-confirm"),
                ) { Text("Take them back", color = c.accentText, style = HopTheme.type.label) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { asking = false }) { Text("Cancel", color = c.text, style = HopTheme.type.label) }
            },
        )
    }
}

/** One calm line about why nothing is arriving, and what happens to what you post meanwhile. */
@Composable
fun ReachBanner(reach: Reach, onInvite: () -> Unit) {
    val c = HopTheme.colors
    val (title, body) = when (reach) {
        Reach.Offline -> "You're offline" to "Anything you post is saved on ${DeviceWords.thisDevice} and goes out when you're back online."
        Reach.Alone -> "Nobody to sync with yet" to "Hop connects phone to phone. Invite a friend and you'll see each other's posts."
        Reach.Waiting -> "Your friends' phones aren't reachable right now" to "That's normal when they're asleep or offline. Your posts are saved and reach them when one comes online."
    }
    Column(
        Modifier
            .fillMaxWidth()
            .background(c.surface)
            .padding(horizontal = Space.page, vertical = Space.m)
            .testTag("reach-banner"),
    ) {
        Text(title, style = HopTheme.type.label, color = c.text, modifier = Modifier.testTag("reach-${reach.name.lowercase()}"))
        Text(body, style = HopTheme.type.caption, color = c.secondary)
        if (reach == Reach.Alone) {
            Text(
                "Invite a friend",
                style = HopTheme.type.label,
                color = c.accentText,
                modifier = Modifier.padding(top = Space.xs).clickable(onClick = onInvite).padding(vertical = Space.xs).testTag("reach-invite"),
            )
        }
    }
    Hairline()
}

/** Home's dropdown: everything, only posts, or only photos. */
@Composable
private fun FeedFilterMenu(vm: HomeViewModel) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    val filter by vm.filter.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable { haptics.select(); open = true }
                .padding(horizontal = 8.dp, vertical = 10.dp)
                .testTag("feed-filter"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(filter.title, style = HopTheme.type.label, color = c.secondary)
            Icon(HopIcons.Chevron, null, Modifier.padding(start = 4.dp).size(14.dp).rotate(90f), tint = c.secondary)
        }
        social.hop.ui.components.HopMenu(open, { open = false }) {
            social.hop.data.FeedFilter.entries.forEach { f ->
                social.hop.ui.components.HopMenuItem(f.title, if (f == filter) HopIcons.Check else null) {
                    open = false
                    vm.setFilter(f)
                }
            }
        }
    }
}
