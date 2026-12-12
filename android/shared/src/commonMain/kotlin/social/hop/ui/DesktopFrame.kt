package social.hop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import social.hop.ui.components.hopLinkCursor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.CountBadge
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopMark
import social.hop.ui.components.UnreadDot
import social.hop.ui.theme.HopTheme
import social.hop.util.rememberHaptics

/**
 * How the app's screens are framed. The phone puts the tabs at the bottom; the desktop app
 * (docs/DESKTOP.md) puts them in a rail on the left, keeps screens in a phone-width column in
 * the middle, and shows a chat next to the chat list when the window is wide enough.
 */
enum class RootFrame { Phone, Desktop }

val LocalRootFrame = staticCompositionLocalOf { RootFrame.Phone }

object DesktopLayout {
    /** The column screens are laid out in (the phone's width, roughly). */
    val Column: Dp = 600.dp
    /** A chat is a little wider: bubbles use up to 80% of it. */
    val ChatColumn: Dp = 760.dp
    /** The chat list beside an open chat. */
    val ListPane: Dp = 360.dp
    /** Window width from which a chat opens beside the list. */
    val TwoPaneFrom: Dp = 980.dp
    val RailWidth: Dp = 96.dp

    private val chatRoutes = setOf(Routes.CHAT, Routes.GROUP)

    fun isChat(route: String?): Boolean = route in chatRoutes

    /**
     * The chat on screen (a friend's feed or a group id), or null: where files dropped on the
     * desktop window go, and which chat a pasted picture belongs to.
     */
    val openChat = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    /** The app's navigator, for the desktop window's keyboard shortcuts and tray menu. */
    @Volatile var navigator: Navigator? = null

    /** Keyboard shortcuts of the desktop window; true when [key] was one. */
    fun shortcut(key: Shortcut): Boolean {
        val nav = navigator ?: return false
        when (key) {
            // Never past the first screen (an empty stack is a blank window).
            Shortcut.Back -> if (nav.controller.previousBackStackEntry != null && nav.controller.currentDestination?.route != Routes.HOME) nav.back() else return false
            Shortcut.Search -> if (inApp(nav)) nav.go(Routes.search("")) else return false
            Shortcut.NewPost -> if (inApp(nav)) nav.compose() else return false
            Shortcut.Settings -> if (inApp(nav)) nav.go(Routes.SETTINGS) else return false
            is Shortcut.Tab -> if (!inApp(nav)) return false else nav.tab(listOf(Routes.HOME, Routes.DISCOVER, Routes.NOTIFICATIONS, Routes.MESSAGES, Routes.ME).getOrNull(key.index) ?: return false)
            is Shortcut.Chat -> nav.chat(key.feed)
        }
        return true
    }

    /** Past the splash and onboarding (shortcuts don't jump out of them). */
    private fun inApp(nav: Navigator): Boolean = showsRail(nav.controller.currentDestination?.route)

    sealed interface Shortcut {
        data object Back : Shortcut
        data object Search : Shortcut
        data object NewPost : Shortcut
        data object Settings : Shortcut
        data class Tab(val index: Int) : Shortcut
        data class Chat(val feed: String) : Shortcut
    }

    /** Frame chrome (rail) shows once past the splash and onboarding. */
    fun showsRail(route: String?): Boolean = route != null && route != Routes.SPLASH && route != Routes.ONBOARDING
}

/**
 * The tabs as a rail: the Hop mark, the five tabs with their badges, then Jam and Settings. New
 * post stays the screens' own button, as on the phone.
 *
 * The rail carries the brand: Home has no top bar on the computer (the rail already shows the
 * mark), so the bar's colour role moves here. [social.hop.ui.theme.HopColors.onBarColors] gives
 * the rail's text and icons the same contrast the bar guarantees, in every palette, light, dark
 * and fixed-mode alike, so nothing here needs a per-theme colour of its own.
 */
@Composable
internal fun NavRail(route: String?, state: RootState, nav: Navigator) {
    val base = HopTheme.colors
    val c = base.onBarColors()
    // Read off the palette itself: inside the rail HopTheme.colors is already the bar's own
    // version, where `bar` and `background` have become the same colour.
    val selectedFill = base.railSelected()
    val haptics = rememberHaptics()
    val swipe = LocalAppContainer.current.tabSwipe
    fun open(r: String) {
        swipe.reset(r)
        nav.tab(r)
    }
    androidx.compose.runtime.CompositionLocalProvider(
        social.hop.ui.theme.LocalHopColors provides c,
        androidx.compose.material3.LocalContentColor provides c.text,
    ) {
    Column(
        Modifier.width(DesktopLayout.RailWidth).fillMaxHeight().background(c.background).padding(vertical = 18.dp).testTag("nav-rail"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        HopMark(size = 30.dp)
        Spacer(Modifier.height(18.dp))

        @Composable
        fun item(r: String, icon: ImageVector, selectedIcon: ImageVector, label: String, badge: Boolean = false, count: Int = 0) {
            val selected = route == r || (r == Routes.MESSAGES && DesktopLayout.isChat(route))
            RailItem(label, selected, selectedFill, tag = "tab-$r", onClick = { if (!selected) haptics.select(); open(r) }) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(if (selected) selectedIcon else icon, null, Modifier.size(25.dp), tint = if (selected) c.text else c.secondary)
                    if (badge) UnreadDot(Modifier.offset(x = 12.dp, y = (-10).dp), size = 7.dp)
                    CountBadge(count, Modifier.align(Alignment.Center).offset(x = 14.dp, y = (-10).dp), minSize = 17.dp, tag = "badge-$r")
                }
            }
        }
        item(Routes.HOME, HopIcons.Home, HopIcons.HomeFilled, "Home")
        item(Routes.DISCOVER, HopIcons.Discover, HopIcons.DiscoverFilled, "Discover")
        item(Routes.NOTIFICATIONS, HopIcons.Bell, HopIcons.BellFilled, "Notifications", badge = state.unreadNotifications > 0)
        item(Routes.MESSAGES, HopIcons.Messages, HopIcons.MessagesFilled, "Messages", count = state.unreadMessages)
        RailItem("You", route == Routes.ME, selectedFill, tag = "tab-me", onClick = { haptics.select(); open(Routes.ME) }) {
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
            } else {
                Box(Modifier.size(30.dp))
            }
        }
        Spacer(Modifier.weight(1f))
        // jam (#92): a Jam of my own, for friends to drop into. On the phone this lives on Home's
        // top bar; the computer has no such bar, so it sits with the rail's other actions.
        var personal by remember { mutableStateOf(false) }
        RailItem("Jam", selected = false, selectedFill, tag = "rail-jam", onClick = { haptics.tick(); personal = true }) {
            Icon(HopIcons.Jam, null, Modifier.size(24.dp), tint = c.secondary)
        }
        if (personal) social.hop.ui.jam.JamPersonalSheet(onDismiss = { personal = false })
        RailItem("Settings", route == Routes.SETTINGS, selectedFill, tag = "rail-settings", onClick = { nav.go(Routes.SETTINGS) }) {
            Icon(HopIcons.Settings, null, Modifier.size(24.dp), tint = if (route == Routes.SETTINGS) c.text else c.secondary)
        }
    }
    }
}

@Composable
private fun RailItem(label: String, selected: Boolean, selectedFill: androidx.compose.ui.graphics.Color, tag: String, onClick: () -> Unit, icon: @Composable () -> Unit) {
    val c = HopTheme.colors
    // A mouse needs to see what it is about to hit: the hand cursor and a soft fill on hover.
    // Both are inert on the phone (nothing emits hover there, and the icon is a no-op).
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Column(
        Modifier
            .width(84.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(
                when {
                    selected -> selectedFill
                    hovered -> selectedFill.copy(alpha = 0.5f)
                    else -> androidx.compose.ui.graphics.Color.Transparent
                },
            )
            .clickable(interaction, null, role = Role.Tab, onClick = onClick)
            .hopLinkCursor()
            .padding(vertical = 8.dp)
            .semantics { contentDescription = label }
            .testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.height(30.dp), contentAlignment = Alignment.Center) { icon() }
        Spacer(Modifier.height(3.dp))
        Text(label, style = HopTheme.type.caption, color = if (selected) c.text else c.secondary, maxLines = 1)
    }
}

/** Beside an open chat on a wide window: the chat list. */
@Composable
internal fun ChatListPane(modifier: Modifier = Modifier) {
    Box(modifier.width(DesktopLayout.ListPane).fillMaxHeight().testTag("chat-list-pane")) {
        social.hop.ui.messages.MessagesScreen()
    }
}

/** The width a screen gets inside the desktop frame. */
internal fun desktopColumn(route: String?): Dp = if (DesktopLayout.isChat(route)) DesktopLayout.ChatColumn else DesktopLayout.Column

@Composable
internal fun FillWidth(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) { content() }
}

