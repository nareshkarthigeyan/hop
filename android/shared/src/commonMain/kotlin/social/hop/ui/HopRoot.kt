package social.hop.ui

import social.hop.ui.components.hopArrowCursor
import social.hop.platform.DeviceWords
import social.hop.ui.messages.nudgeShake
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import social.hop.ui.common.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import androidx.compose.ui.zIndex
import androidx.compose.foundation.layout.statusBarsPadding
import social.hop.AppContainer
import social.hop.data.model.HopEvent
import social.hop.data.model.Profile
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.hopViewModel
import social.hop.ui.compose.ComposeScreen
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopMark
import social.hop.ui.components.LocalNavAnimatedScope
import social.hop.ui.components.LocalNow
import social.hop.ui.components.LocalSharedScope
import social.hop.ui.components.UnreadDot
import social.hop.ui.discover.DiscoverScreen
import social.hop.ui.home.HomeScreen
import social.hop.ui.invite.InviteScreen
import social.hop.ui.messages.ChatScreen
import social.hop.ui.messages.MessagesScreen
import social.hop.ui.messages.NewMessageScreen
import social.hop.ui.notifications.NotificationsScreen
import social.hop.ui.onboarding.OnboardingScreen
import social.hop.ui.profile.FriendsScreen
import social.hop.ui.profile.ProfileScreen
import social.hop.ui.settings.EditProfileScreen
import social.hop.ui.settings.SettingsScreen
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Motion
import social.hop.util.rememberHaptics

data class RootState(
    val start: String? = null,
    val me: Profile? = null,
    val unreadNotifications: Int = 0,
    val unreadMessages: Int = 0,
)

@OptIn(kotlinx.coroutines.FlowPreview::class)
class RootViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(RootState())
    val state = _state.asStateFlow()
    /** Badge refresh requests; bursts of events collapse into one load. */
    private val refreshes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)

    init {
        viewModelScope.launch {
            val me = runCatching { container.session.ensureOpen() }.getOrNull()
            if (me != null) {
                container.prefs.setOnboardingDone(true)
                runCatching { container.backend.start() }
            }
            _state.value = _state.value.copy(start = if (me != null) Routes.HOME else Routes.ONBOARDING, me = me)
            loadBadges()
        }
        viewModelScope.launch { refreshes.debounce(BADGE_DEBOUNCE_MS).collect { loadBadges() } }
        viewModelScope.launch {
            container.backend.events
                .filter { it is HopEvent.NotificationsChanged || it is HopEvent.MessagesChanged || it is HopEvent.TimelineChanged || it is HopEvent.ProfilesChanged || it is HopEvent.GroupsChanged }
                .collect { refreshBadges() }
        }
        // chat: opening a chat marks it read; muting a chat takes it out of the count.
        viewModelScope.launch { container.chatsRead.collect { refreshBadges() } }
        viewModelScope.launch { container.chatPrefs.muted.drop(1).collect { refreshBadges() } }
    }

    /** Asks for a badge refresh (debounced). */
    fun refreshBadges() {
        refreshes.tryEmit(Unit)
    }

    private suspend fun loadBadges() {
        if (!container.session.opened) return
        val me = runCatching { container.backend.me() }.getOrNull()
        val n = runCatching { container.backend.notifications(100).count { !it.read } }.getOrDefault(0)
        // chat: every unread message, private and group, 0.3 and 0.4, muted chats left out.
        val m = runCatching { container.backend.chatUnreadTotal(container.chatPrefs.muted.value) }.getOrDefault(0)
        _state.value = _state.value.copy(me = me ?: _state.value.me, unreadNotifications = n, unreadMessages = m)
    }

    private companion object {
        const val BADGE_DEBOUNCE_MS = 350L
    }
}

/** The whole app UI. Tests render this directly with their own [AppContainer]. */
@Composable
fun HopRoot(
    container: AppContainer,
    deepLink: String? = null,
    onDeepLinkHandled: () -> Unit = {},
    /** Forces reduced motion; UI tests pass true so looping animations never block idling. */
    reducedMotion: Boolean? = null,
    /** Phone: tabs at the bottom. Desktop: a rail, a centred column and two-pane chats. */
    frame: RootFrame = RootFrame.Phone,
) {
    // feed: Settings > Appearance, applied at once; the onboarding theme tour shows others for a moment.
    val saved by container.feedLocal.state.collectAsStateWithLifecycle()
    val preview by container.themePreview.collectAsStateWithLifecycle()
    val palette = preview?.palette ?: saved.palette
    val dark = (preview?.mode ?: saved.themeMode).isDark(androidx.compose.foundation.isSystemInDarkTheme())
    HopTheme(darkTheme = dark, reducedMotion = reducedMotion, palette = palette) {
        CompositionLocalProvider(LocalAppContainer provides container) {
            val controller = rememberNavController()
            val navigator = remember(controller) { Navigator(controller) }
            val now by produceState(container.clock()) {
                while (true) {
                    delay(30_000)
                    value = container.clock()
                }
            }
            CompositionLocalProvider(LocalNavigator provides navigator, LocalNow provides now, LocalRootFrame provides frame) {
                // Hop's arrow over the whole window (the desktop; the phone has no pointer).
                Box(if (frame == RootFrame.Desktop) Modifier.fillMaxSize().then(Modifier.hopArrowCursor()) else Modifier.fillMaxSize()) {
                    RootContent(container, navigator, deepLink, onDeepLinkHandled)
                }
            }
        }
    }
}

@Composable
private fun RootContent(container: AppContainer, nav: Navigator, deepLink: String?, onDeepLinkHandled: () -> Unit) {
    val vm = hopViewModel { RootViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val entry by nav.controller.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val c = HopTheme.colors
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        container.toasts.collect { msg ->
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(msg)
        }
    }
    LaunchedEffect(state.start) {
        if (nav.controller.currentDestination?.route != Routes.SPLASH) return@LaunchedEffect
        when (state.start) {
            Routes.HOME -> nav.toMain()
            Routes.ONBOARDING -> nav.toOnboarding()
        }
    }
    LaunchedEffect(route) {
        if (route in Routes.tabs) vm.refreshBadges()
    }
    // After the first arrival on Home, handle any pending deep link (notification tap, debug route).
    val ready = route != null && route != Routes.SPLASH && route != Routes.ONBOARDING
    LaunchedEffect(deepLink, ready) {
        if (deepLink != null && ready) {
            // An invite link that onboarding already used needs no second screen.
            val stale = deepLink == Routes.INVITE && container.pendingInvite.value == null
            if (stale) Unit else if (deepLink in Routes.tabs) nav.tabFresh(deepLink) else nav.go(deepLink)
            onDeepLinkHandled()
        }
    }
    NotificationPermissionOnce(route == Routes.HOME)

    // The share sheet and the block confirmation for any post's buttons and ⋯ menu.
    val sharing by container.sharing.collectAsStateWithLifecycle()
    sharing?.let { post -> social.hop.ui.share.PostShareSheet(post, onDismiss = { container.sharing.value = null }) }
    val blocking by container.blocking.collectAsStateWithLifecycle()
    blocking?.let { p -> BlockConfirm(p, onDismiss = { container.blocking.value = null }) }

    // testTagsAsResourceId: UI automation (uiautomator, the adb e2e script) finds elements by test tag.
    val call by container.calls.state.collectAsStateWithLifecycle()
    val callMinimized by container.calls.minimized.collectAsStateWithLifecycle()
    val viewer by container.images.viewer.collectAsStateWithLifecycle()
    // jam: off the tabs the mini-player sits above the keyboard, so the screens above it must
    // not pad for the keyboard (or the navigation bar) again: that left an empty gap.
    val jamNow by container.jam.jam.collectAsStateWithLifecycle()
    val jamExpanded by container.jam.expanded.collectAsStateWithLifecycle()
    val jamBarOffTabs = jamNow != null && !jamExpanded && route !in Routes.tabs
    Box(Modifier.fillMaxSize().background(c.background).semantics { testTagsAsResourceId = true }) {
        ConsentInterstitial(Modifier.zIndex(10f), onOnboarding = route == Routes.ONBOARDING || route == Routes.SPLASH)
        val desktop = LocalRootFrame.current == RootFrame.Desktop
        if (desktop) androidx.compose.runtime.DisposableEffect(nav) { DesktopLayout.navigator = nav; onDispose { if (DesktopLayout.navigator === nav) DesktopLayout.navigator = null } }
        if (desktop) LaunchedEffect(entry) { DesktopLayout.openChat.value = if (DesktopLayout.isChat(route)) entry?.arguments.let { it.str("feed") ?: it.str("id") } else null }
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        val twoPane = desktop && DesktopLayout.isChat(route) && maxWidth >= DesktopLayout.TwoPaneFrom
        androidx.compose.foundation.layout.Row(Modifier.fillMaxSize()) {
        if (desktop && DesktopLayout.showsRail(route)) {
            NavRail(route, state, nav)
            social.hop.ui.components.VerticalHairline(Modifier.fillMaxHeight())
        }
        if (twoPane) {
            ChatListPane()
            social.hop.ui.components.VerticalHairline(Modifier.fillMaxHeight())
        }
        Column(Modifier.weight(1f).fillMaxSize().nudgeShake()) { // chat lane (#99): a nudge shakes the screen
            val callBarShown = call != null && callMinimized && call?.ended == false
            AnimatedVisibility(callBarShown, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                val last = remember { mutableStateOf(call) }
                if (call != null) last.value = call
                last.value?.let { social.hop.ui.call.ReturnToCallBar(it) { container.calls.minimized.value = false } }
            }
            // The call bar already pads for the status bar; screens below must not pad again.
            SharedTransitionLayout(
                Modifier
                    .weight(1f)
                    .then(if (callBarShown) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier)
                    .then(if (jamBarOffTabs) Modifier.consumeWindowInsets(WindowInsets.navigationBars.union(WindowInsets.ime)) else Modifier),
            ) {
                val reduced = HopTheme.reducedMotion
                CompositionLocalProvider(LocalSharedScope provides this) {
                    // Desktop: screens keep the phone's width, centred in the window.
                    val column = if (desktop) Modifier.fillMaxHeight().widthIn(max = desktopColumn(route)).fillMaxWidth() else Modifier.fillMaxSize()
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    NavHost(
                        navController = nav.controller,
                        startDestination = Routes.SPLASH,
                        modifier = column,
                        // Reduced motion: screens swap with a short fade instead of sliding.
                        enterTransition = { if (reduced) reducedEnter(this) else enter(this) },
                        exitTransition = { if (reduced) reducedExit(this) else exit(this) },
                        popEnterTransition = { if (reduced) reducedEnter(this) else popEnter(this) },
                        popExitTransition = { if (reduced) reducedExit(this) else popExit(this) },
                    ) { graph() }
                    }
                }
            }
            // jam: docked above the bottom bar (or the keyboard); no picture while something covers it
            social.hop.ui.jam.JamMiniBar(aboveKeyboard = route !in Routes.tabs, showVideo = viewer == null && (call == null || callMinimized))
            AnimatedVisibility(
                visible = route in Routes.tabs && !desktop,
                enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
            ) {
                BottomBar(route, state, nav)
            }
        }
        }
        }
        AnimatedVisibility(
            visible = viewer != null,
            enter = fadeIn(tween(Motion.MEDIUM)),
            exit = fadeOut(tween(Motion.MEDIUM)),
        ) {
            // Keep the last request while fading out.
            val last = remember { mutableStateOf(viewer) }
            if (viewer != null) last.value = viewer
            last.value?.let { req -> social.hop.ui.components.ImageViewer(req, onDismiss = { container.images.viewer.value = null }) }
        }
        AnimatedVisibility(
            visible = call != null && !callMinimized,
            enter = if (HopTheme.reducedMotion) fadeIn(tween(Motion.FAST)) else fadeIn(tween(Motion.MEDIUM)) + androidx.compose.animation.slideInVertically(tween(Motion.MEDIUM)) { it / 12 },
            exit = fadeOut(tween(Motion.MEDIUM)),
        ) {
            val last = remember { mutableStateOf(call) }
            if (call != null) last.value = call
            last.value?.let { social.hop.ui.call.CallScreen(container.calls, it) }
        }
        social.hop.ui.karma.KarmaCelebrationHost(container.karma, Modifier.align(Alignment.TopCenter))
        social.hop.ui.jam.JamOverlay() // jam
        social.hop.ui.messages.NudgePopupHost(Modifier.align(Alignment.TopCenter)) // chat lane (#99)
        SnackbarHost(
            snackbar,
            Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .imePadding()
                .padding(bottom = when (route) { Routes.HOME -> 140.dp; in Routes.tabs -> 72.dp; else -> 16.dp }),
        ) { data ->
            // A flat ink pill: no elevation, no action button.
            Box(
                Modifier
                    .padding(horizontal = 16.dp)
                    .fillMaxWidth()
                    .background(c.text, RoundedCornerShape(14.dp))
                    .padding(horizontal = 18.dp, vertical = 14.dp)
                    .testTag("toast"),
            ) { Text(data.visuals.message, style = HopTheme.type.callout, color = c.background) }
        }
    }
}

private fun NavGraphBuilder.graph() {
    val key = navArgument("key") { type = NavType.StringType; nullable = true; defaultValue = null }
    screen(Routes.SPLASH) { Splash() }
    screen(Routes.ONBOARDING) { OnboardingScreen() }
    screen(Routes.HOME) { HomeScreen() }
    screen(Routes.DISCOVER) { DiscoverScreen() }
    screen(Routes.NOTIFICATIONS) { NotificationsScreen() }
    screen(Routes.MESSAGES) { MessagesScreen() }
    screen(Routes.ME) { ProfileScreen(feed = null, sharedKey = null, isTab = true) }
    screen(Routes.THREAD, listOf(navArgument("id") { type = NavType.StringType }, key)) {
        social.hop.ui.thread.ThreadScreen(it.arguments.str("id")!!, it.arguments.str("key"))
    }
    screen(Routes.PROFILE, listOf(navArgument("feed") { type = NavType.StringType }, key)) {
        ProfileScreen(it.arguments.str("feed"), it.arguments.str("key"))
    }
    screen(
        Routes.COMPOSE,
        listOf(
            navArgument("replyTo") { type = NavType.StringType; nullable = true; defaultValue = null },
            navArgument("quote") { type = NavType.StringType; nullable = true; defaultValue = null },
            navArgument("draft") { type = NavType.StringType; nullable = true; defaultValue = null }, // feed
        ),
    ) { ComposeScreen(it.arguments.str("replyTo"), it.arguments.str("quote"), it.arguments.str("draft")) }
    screen(Routes.FOLLOWS, listOf(navArgument("feed") { type = NavType.StringType }, navArgument("which") { type = NavType.StringType })) {
        FriendsScreen(it.arguments.str("feed")!!, it.arguments.str("which")!!)
    }
    screen(Routes.CHAT, listOf(navArgument("feed") { type = NavType.StringType })) { ChatScreen(it.arguments.str("feed")!!) }
    screen(Routes.SEARCH, listOf(navArgument("q") { type = NavType.StringType; nullable = true; defaultValue = null })) {
        DiscoverScreen(initialQuery = it.arguments.str("q"), showBack = true)
    }
    screen(Routes.INVITE) { InviteScreen() }
    screen(Routes.SETTINGS) { SettingsScreen() }
    // settings: one category of Settings, and everyone in Credits.
    screen(social.hop.ui.settings.SettingsRoutes.SECTION, listOf(navArgument("section") { type = NavType.StringType })) { // settings
        social.hop.ui.settings.SettingsSectionScreen(it.arguments.str("section"))
    }
    screen(social.hop.ui.settings.SettingsRoutes.CONTRIBUTORS) { social.hop.ui.settings.ContributorsScreen() } // settings
    screen(social.hop.ui.settings.SettingsRoutes.LICENCES) { social.hop.ui.settings.LicencesScreen() } // settings
    screen(social.hop.ui.settings.SettingsRoutes.DELETE_ACCOUNT) { social.hop.ui.settings.DeleteAccountScreen() } // account
    screen(social.hop.ui.settings.SettingsRoutes.DEVICES) { social.hop.ui.settings.DevicesScreen() } // multi-device (#126)
    if (social.hop.HopBuild.debug) { // mascot
        screen(social.hop.ui.settings.SettingsRoutes.MASCOT_GALLERY) { social.hop.ui.mascot.MascotGalleryScreen(onBack = LocalNavigator.current::back) }
    }
    screen(social.hop.ui.settings.SettingsRoutes.CONSENT) { social.hop.ui.onboarding.ConsentSettingsScreen(onBack = LocalNavigator.current::back) }
    screen(Routes.EDIT_PROFILE) { EditProfileScreen() }
    screen(social.hop.ui.profile.ProfileRoutes.ALBUMS) { social.hop.ui.profile.AlbumsScreen() } // profile
    screen(social.hop.ui.profile.ProfileRoutes.ARCHIVE) { social.hop.ui.profile.ArchiveScreen() } // profile
    screen(social.hop.ui.profile.ProfileRoutes.LINKS) { social.hop.ui.profile.LinksEditScreen() } // profile
    // The profile's "Share media": the composer, already in Media mode.
    screen(Routes.NEW_PHOTO) { ComposeScreen(replyTo = null, quote = null, draft = null, startInMedia = true) }
    screen(Routes.NEW_MESSAGE) { NewMessageScreen() }
    screen(Routes.GUIDELINES) { GuidelinesScreen() }
    screen(Routes.BACKUP_WORDS) { social.hop.ui.backup.BackupWordsScreen() }
    screen(Routes.STORAGE) { social.hop.ui.settings.StorageScreen() }
    screen(Routes.MONEY) { social.hop.ui.money.MoneyScreen() } // money lane (#95)
    // jam (#125): the music library.
    screen(social.hop.ui.jam.MusicRoutes.LIBRARY) { social.hop.ui.jam.MusicLibraryScreen() }
    screen(social.hop.ui.jam.MusicRoutes.PLAYLIST, listOf(navArgument("id") { type = NavType.StringType })) { social.hop.ui.jam.PlaylistScreen(it.arguments.str("id")!!) }
    screen(social.hop.ui.jam.MusicRoutes.SEND, listOf(navArgument("id") { type = NavType.StringType })) { social.hop.ui.jam.SendPlaylistScreen(it.arguments.str("id")!!) }
    screen(Routes.NEW_GROUP) { social.hop.ui.messages.NewGroupScreen() }
    screen(Routes.GROUP, listOf(navArgument("id") { type = NavType.StringType })) { social.hop.ui.messages.GroupChatScreen(it.arguments.str("id")!!) }
    screen(Routes.GROUP_INFO, listOf(navArgument("id") { type = NavType.StringType })) { social.hop.ui.messages.GroupInfoScreen(it.arguments.str("id")!!) }
    screen(Routes.GROUP_ADD, listOf(navArgument("id") { type = NavType.StringType })) { social.hop.ui.messages.GroupAddScreen(it.arguments.str("id")!!) }
    // profile (#68)
    screen(Routes.GROUP_INVITE, listOf(navArgument("id") { type = NavType.StringType })) { social.hop.ui.groups.GroupInviteScreen(it.arguments.str("id")!!) }
    screen(Routes.JOIN_GROUP, listOf(navArgument("code") { type = NavType.StringType; defaultValue = "" })) { social.hop.ui.groups.JoinGroupScreen(it.arguments.str("code").orEmpty()) }
    screen(Routes.JOIN_JAM, listOf(navArgument("code") { type = NavType.StringType; defaultValue = "" })) { social.hop.ui.jam.JamLinkScreen(it.arguments.str("code").orEmpty()) } // #130
    // chat
    screen(Routes.CHAT_INFO, listOf(navArgument("feed") { type = NavType.StringType })) { social.hop.ui.messages.info.ChatInfoScreen(it.arguments.str("feed")!!) } // chat
    screen(Routes.SHARE_TO_CHAT, listOf(navArgument("post") { type = NavType.StringType })) { social.hop.ui.messages.ShareToChatScreen(it.arguments.str("post")!!) }
    screen(Routes.FORWARD, listOf(navArgument("chat") { type = NavType.StringType }, navArgument("id") { type = NavType.StringType })) {
        social.hop.ui.messages.ForwardScreen(it.arguments.str("chat")!!, it.arguments.str("id")!!)
    }

    screen(GrowthRoutes.SHARE) { social.hop.ui.share.ShareScreen() } // growth
    screen(GrowthRoutes.NETWORK) { social.hop.ui.network.NetworkScreen() } // growth
    // graph: you, your friends and theirs, from Discover.
    screen(social.hop.ui.discover.graph.GraphRoutes.PEOPLE_GRAPH) { social.hop.ui.discover.graph.PeopleGraphScreen() }
    // feed
    screen(Routes.BOOKMARKS) { social.hop.ui.feed.BookmarksScreen() }
    screen(Routes.DRAFTS) { social.hop.ui.feed.DraftsScreen() }
    screen(Routes.MUTED_WORDS) { social.hop.ui.feed.MutedWordsScreen() }
    screen(Routes.BLOCKED) { social.hop.ui.feed.BlockedScreen() }
    // links
    screen(Routes.BROWSER, listOf(navArgument("url") { type = NavType.StringType; nullable = true; defaultValue = null })) {
        social.hop.ui.browser.BrowserScreen(it.arguments.str("url").orEmpty())
    }
}

private fun NavGraphBuilder.screen(
    route: String,
    arguments: List<androidx.navigation.NamedNavArgument> = emptyList(),
    content: @Composable (NavBackStackEntry) -> Unit,
) {
    composable(route, arguments) { entry ->
        CompositionLocalProvider(
            LocalNavAnimatedScope provides this,
            social.hop.ui.components.LocalSharedKeyScope provides entry.id,
        ) { content(entry) }
    }
}

private val DURATION = Motion.SLOW

private fun isTab(e: NavBackStackEntry) = e.destination.route in Routes.tabs
private fun isCompose(e: NavBackStackEntry) = e.destination.route == Routes.COMPOSE || e.destination.route == Routes.NEW_PHOTO

private fun reducedEnter(s: AnimatedContentTransitionScope<NavBackStackEntry>): EnterTransition =
    if (isTab(s.targetState) && isTab(s.initialState)) EnterTransition.None else fadeIn(tween(Motion.FAST))

private fun reducedExit(s: AnimatedContentTransitionScope<NavBackStackEntry>): ExitTransition =
    if (isTab(s.targetState) && isTab(s.initialState)) ExitTransition.None else fadeOut(tween(Motion.FAST))

private fun enter(s: AnimatedContentTransitionScope<NavBackStackEntry>): EnterTransition = when {
    // Between tabs (a tap on the bar, or a sideways swipe) nothing animates: a cross-fade builds and draws both
    // screens at once under a changing transparency, which a mid-range phone cannot do at 60 frames a second.
    isTab(s.targetState) && isTab(s.initialState) -> EnterTransition.None
    isTab(s.targetState) && (s.initialState.destination.route == Routes.SPLASH || s.initialState.destination.route == Routes.ONBOARDING) -> fadeIn(tween(Motion.MEDIUM))
    isCompose(s.targetState) -> slideInVertically(tween(DURATION)) { it / 3 } + fadeIn(tween(DURATION))
    else -> slideInHorizontally(tween(DURATION)) { it } + fadeIn(tween(Motion.FAST))
}

private fun exit(s: AnimatedContentTransitionScope<NavBackStackEntry>): ExitTransition = when {
    isTab(s.targetState) && isTab(s.initialState) -> ExitTransition.None
    isCompose(s.targetState) -> fadeOut(tween(DURATION))
    else -> slideOutHorizontally(tween(DURATION)) { -it / 4 } + fadeOut(tween(DURATION))
}

private fun popEnter(s: AnimatedContentTransitionScope<NavBackStackEntry>): EnterTransition = when {
    isCompose(s.initialState) -> fadeIn(tween(DURATION))
    else -> slideInHorizontally(tween(DURATION)) { -it / 4 } + fadeIn(tween(DURATION))
}

private fun popExit(s: AnimatedContentTransitionScope<NavBackStackEntry>): ExitTransition = when {
    isCompose(s.initialState) -> slideOutVertically(tween(DURATION)) { it / 3 } + fadeOut(tween(DURATION))
    else -> slideOutHorizontally(tween(DURATION)) { it } + fadeOut(tween(DURATION))
}

@Composable
private fun GuidelinesScreen() {
    val nav = LocalNavigator.current
    Column(Modifier.fillMaxSize().background(HopTheme.colors.background).navigationBarsPadding()) {
        social.hop.ui.components.HopTopBar("How Hop works", onBack = nav::back, showDivider = false)
        social.hop.ui.onboarding.Guidelines(onDone = nav::back, doneLabel = "Done")
    }
}

@Composable
private fun Splash() {
    Box(Modifier.fillMaxSize().background(HopTheme.colors.background), contentAlignment = Alignment.Center) {
        HopMark(size = 40.dp)
    }
}

@Composable
private fun BottomBar(route: String?, state: RootState, nav: Navigator) {
    val c = HopTheme.colors.onBarColors()
    androidx.compose.runtime.CompositionLocalProvider(social.hop.ui.theme.LocalHopColors provides c) { BottomBarContent(route, state, nav, c) }
}

@Composable
private fun BottomBarContent(route: String?, state: RootState, nav: Navigator, c: social.hop.ui.theme.HopColors) {
    val haptics = rememberHaptics()
    val swipe = LocalAppContainer.current.tabSwipe
    // Tapping a tab opens its first page, not wherever a swipe left it.
    fun open(r: String) {
        swipe.reset(r)
        nav.tab(r)
    }
    Column(Modifier.fillMaxWidth().background(c.background).navigationBarsPadding()) {
        Hairline()
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            @Composable
            fun item(r: String, icon: ImageVector, selectedIcon: ImageVector, label: String, badge: Boolean = false, count: Int = 0) {
                val selected = route == r
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clickable(remember { MutableInteractionSource() }, null, role = Role.Tab) {
                            if (!selected) haptics.select()
                            open(r)
                        }
                        .semantics { contentDescription = label }
                        .testTag("tab-$r"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(if (selected) selectedIcon else icon, null, Modifier.size(25.dp), tint = if (selected) c.text else c.secondary)
                    if (badge) UnreadDot(Modifier.offset(x = 12.dp, y = (-10).dp), size = 7.dp)
                    // chat: the number of unread messages, 1–99 then 99+.
                    social.hop.ui.components.CountBadge(
                        count,
                        Modifier.align(Alignment.Center).offset(x = 14.dp, y = (-10).dp),
                        minSize = 17.dp,
                        tag = "badge-$r",
                    )
                }
            }
            item(Routes.HOME, HopIcons.Home, HopIcons.HomeFilled, "Home")
            item(Routes.DISCOVER, HopIcons.Discover, HopIcons.DiscoverFilled, "Discover")
            item(Routes.NOTIFICATIONS, HopIcons.Bell, HopIcons.BellFilled, "Notifications", badge = state.unreadNotifications > 0)
            item(Routes.MESSAGES, HopIcons.Messages, HopIcons.MessagesFilled, if (state.unreadMessages > 0) "Messages, ${social.hop.ui.components.BadgeCount.spoken(state.unreadMessages)}" else "Messages", count = state.unreadMessages)
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxSize()
                    .clickable(remember { MutableInteractionSource() }, null, role = Role.Tab) { haptics.select(); open(Routes.ME) }
                    .semantics { contentDescription = "Your profile" }
                    .testTag("tab-me"),
                contentAlignment = Alignment.Center,
            ) {
                val me = state.me
                if (me != null) {
                    Box(
                        Modifier
                            .size(30.dp)
                            .then(
                                if (route == Routes.ME) {
                                    Modifier.background(c.text, social.hop.ui.avatar.AvatarOutline).padding(2.dp)
                                        .background(c.background, social.hop.ui.avatar.AvatarOutline).padding(1.5.dp)
                                } else {
                                    Modifier.padding(3.5.dp)
                                },
                            ),
                    ) { Avatar(me, 23.dp) }
                }
            }
        }
    }
}

/**
 * Asks for the notification permission once per install, on Home, for anyone who never saw
 * the onboarding step (an update from an older version, a restore). The "asked" flag lives in
 * DataStore, so a restart never asks again; after that only a tap (the Home checklist,
 * Settings) asks.
 */
@Composable
private fun NotificationPermissionOnce(active: Boolean) {
    if (social.hop.platform.sdkInt < social.hop.data.NotificationAsk.RUNTIME_SDK) return
    val launcher = social.hop.platform.rememberPermissionRequest() { }
    val container = LocalAppContainer.current
    LaunchedEffect(active) {
        val context = container.context ?: return@LaunchedEffect
        if (!active) return@LaunchedEffect
        val granted = social.hop.platform.hasPermission(context, social.hop.platform.Permissions.POST_NOTIFICATIONS)
        val asked = runCatching { container.starter.current().notificationsAsked }.getOrDefault(true)
        if (social.hop.data.NotificationAsk.shouldAutoAsk(social.hop.platform.sdkInt, granted, asked)) {
            runCatching { container.starter.setNotificationsAsked(prompted = true) }
            launcher.launch(social.hop.platform.Permissions.POST_NOTIFICATIONS)
        }
    }
}

/** "Block @x?" from a post's ⋯ menu: the same promise as blocking from their profile. */
@Composable
private fun BlockConfirm(p: social.hop.data.model.Profile, onDismiss: () -> Unit) {
    val container = LocalAppContainer.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val c = HopTheme.colors
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text("Block ${p.name}?", style = HopTheme.type.title, color = c.text) },
        text = {
            Text(
                "They'll no longer be your friend, and you won't see their posts, replies or notifications. Their messages and calls won't reach you. This stays on ${DeviceWords.yourDevice}; they aren't told.",
                style = HopTheme.type.callout, color = c.secondary,
            )
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                onDismiss()
                scope.launch {
                    runCatching { container.block(p) }
                        .onSuccess { container.toast("Blocked. You won't see ${p.name} anywhere, and their messages and calls won't reach you.") }
                }
            }) { Text("Block", color = c.danger, style = HopTheme.type.label) }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Cancel", color = c.text, style = HopTheme.type.label) }
        },
    )
}

/**
 * Existing users who haven't agreed to the current [social.hop.ui.onboarding.Consent.VERSION]
 * see the consent screen once, over everything, and can't continue without agreeing.
 */
@Composable
private fun ConsentInterstitial(modifier: Modifier, onOnboarding: Boolean) {
    val container = LocalAppContainer.current
    val settings by container.prefs.settings.collectAsStateWithLifecycle(initialValue = null)
    val s = settings ?: return
    if (onOnboarding || !social.hop.ui.onboarding.Consent.interstitial(s)) return
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val activity = social.hop.platform.LocalPlatformActivity.current
    androidx.compose.ui.backhandler.BackHandler { activity?.let { social.hop.platform.finishActivity(it) } }
    val desktop = LocalRootFrame.current == RootFrame.Desktop
    // Desktop: the phone-width card in the middle of the window.
    Box(if (desktop) modifier.fillMaxSize().background(HopTheme.colors.background) else modifier, contentAlignment = Alignment.TopCenter) {
        social.hop.ui.onboarding.ConsentScreen(
            onAgree = { scope.launch { container.prefs.setConsent(social.hop.ui.onboarding.Consent.VERSION, container.clock()) } },
            onBack = null,
            update = s.consentVersion > 0,
            modifier = (if (desktop) Modifier.widthIn(max = DesktopLayout.Column) else Modifier).statusBarsPadding(),
        )
    }
}
