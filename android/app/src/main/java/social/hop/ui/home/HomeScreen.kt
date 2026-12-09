package social.hop.ui.home

import social.hop.ui.common.LocalAppContainer
import social.hop.ui.tabSwipeAtEdges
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.model.HopEvent
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.service.SyncController
import social.hop.ui.common.PostList
import social.hop.ui.common.PostListViewModel
import social.hop.ui.common.PostPager
import social.hop.ui.common.hopViewModel
import social.hop.ui.common.rememberPostActions
import social.hop.ui.components.EmptyState
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopMark
import social.hop.ui.components.HopTabs
import social.hop.ui.components.HopTopBar
import social.hop.ui.theme.HopTheme
import social.hop.util.rememberHaptics

/** Why nothing may be arriving right now; null when at least one peer is connected. */
enum class Reach { Offline, Alone, Waiting }

class HomeViewModel(container: AppContainer) : PostListViewModel(container) {
    val following = PostPager(viewModelScope) { limit, before -> backend.homeTimeline(limit, before) }
    val network = PostPager(viewModelScope) { limit, before -> backend.networkTimeline(limit, before) }
    val justPosted = container.justPosted
    private val _reach = MutableStateFlow<Reach?>(null)
    val reach = _reach.asStateFlow()
    private val shownAt = container.clock()

    override fun pagers() = listOf(following, network)

    init {
        following.start()
        network.start()
        viewModelScope.launch {
            backend.events.filter { it is HopEvent.TimelineChanged || it is HopEvent.ProfilesChanged || it is HopEvent.ImageReady }.collect {
                following.reloadSilently()
                network.reloadSilently()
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
        val status = runCatching { backend.status() }.getOrNull() ?: return
        val following = runCatching { backend.me().followingCount }.getOrDefault(0)
        val elapsed = container.clock() - shownAt
        // The OS knows about airplane mode / no signal immediately; the node's own view
        // (relay connection, peers) only notices once connections time out.
        val noNetwork = container.context?.let { !SyncController.hasNetwork(it) } ?: false
        _reach.value = when {
            noNetwork -> Reach.Offline
            status.peers > 0 -> null
            !status.online && elapsed > OFFLINE_GRACE_MS -> Reach.Offline
            following == 0 -> Reach.Alone
            elapsed > WAITING_GRACE_MS -> Reach.Waiting
            else -> null
        }
    }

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
    val pager = rememberPagerState { 2 }
    val scope = rememberCoroutineScope()
    val following by vm.following.state.collectAsStateWithLifecycle()
    val network by vm.network.state.collectAsStateWithLifecycle()
    val justPosted by vm.justPosted.collectAsStateWithLifecycle()
    val followingList = rememberLazyListState()
    val networkList = rememberLazyListState()
    val reach by vm.reach.collectAsStateWithLifecycle()

    // A swipe back from Explore arrives on Network, not Following.
    val swipe = LocalAppContainer.current.tabSwipe
    LaunchedEffect(Unit) {
        swipe.homePage.collect { p ->
            if (p != null) {
                pager.scrollToPage(p.coerceIn(0, 1))
                swipe.homePage.value = null
            }
        }
    }

    // Your new post lands at the top: scroll there once it's in the list (a list
    // keeps its anchor item in view when rows are inserted above it).
    val postedInList = justPosted != null && following.items.any { it.id == justPosted }
    LaunchedEffect(justPosted, postedInList) {
        if (justPosted != null) {
            pager.scrollToPage(0)
            followingList.animateScrollToItem(0)
        }
    }

    Column(Modifier.fillMaxSize().background(HopTheme.colors.background)) {
        HopTopBar(
            showDivider = false,
            centered = true,
            titleContent = { HopMark(size = 26.dp) },
            actions = {
                HopIconButton(HopIcons.PersonAdd, "Invite a friend", { nav.go(Routes.INVITE) })
            },
        )
        HopTabs(
            tabs = listOf("Following", "Network"),
            selected = pager.currentPage,
            onSelect = {
                haptics.select()
                swipe.pick(Routes.HOME, it)
                if (pager.currentPage == it) {
                    scope.launch { (if (it == 0) followingList else networkList).animateScrollToItem(0) }
                } else {
                    scope.launch { pager.animateScrollToPage(it) }
                }
            },
        )
        social.hop.ui.update.UpdateCard()
        AnimatedVisibility(visible = reach != null) {
            reach?.let { ReachBanner(it, onInvite = { nav.go(Routes.INVITE) }) }
        }
        Box(Modifier.weight(1f).tabSwipeAtEdges { pager.currentPage }) {
            HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { it }) { page ->
                if (page == 0) {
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
                        empty = {
                            EmptyState(
                                title = "Quiet in here",
                                body = "Follow a few people and their posts will arrive here, carried phone to phone.",
                                action = "Find people",
                                onAction = { nav.tab(Routes.DISCOVER) },
                            )
                        },
                    )
                } else {
                    PostList(
                        state = network,
                        actions = actions,
                        onRefresh = vm.network::refresh,
                        onLoadMore = vm.network::loadMore,
                        onRetry = vm.network::retry,
                        listState = networkList,
                        testTag = "home-network",
                        fold = true,
                        empty = {
                            EmptyState(
                                title = "Your network is still small",
                                body = "Network shows posts from friends of friends: people two hops away. It grows as the people you follow follow others.",
                            )
                        },
                    )
                }
            }
            ComposeFab(
                onClick = { haptics.tick(); nav.compose() },
                modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp),
            )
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

/** One calm line about why nothing is arriving, and what happens to what you post meanwhile. */
@Composable
fun ReachBanner(reach: Reach, onInvite: () -> Unit) {
    val c = HopTheme.colors
    val (title, body) = when (reach) {
        Reach.Offline -> "You're offline" to "Anything you post is saved on this phone and goes out when you're back online."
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
