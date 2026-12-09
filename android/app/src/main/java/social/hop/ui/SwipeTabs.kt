package social.hop.ui

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import social.hop.ui.common.LocalAppContainer
import social.hop.util.rememberHaptics

/** One stop in the swipe order: a bottom tab and, for Home and Messages, which of its pages. */
data class SwipePage(val route: String, val inner: Int = 0)

/**
 * Swiping sideways walks one line through the app, left to right the way the tabs read:
 * Following, Network, Explore, Notifications (All, Mentions), then Messages (All, DMs, Groups), then Profile.
 * A swipe to the left moves to the next stop, a swipe to the right to the one before.
 */
object SwipeOrder {
    val pages: List<SwipePage> = listOf(
        SwipePage(Routes.HOME, 0), // Following
        SwipePage(Routes.HOME, 1), // Network
        SwipePage(Routes.DISCOVER), // Explore
        SwipePage(Routes.NOTIFICATIONS, 0), // All
        SwipePage(Routes.NOTIFICATIONS, 1), // Mentions
        SwipePage(Routes.MESSAGES, 0), // All
        SwipePage(Routes.MESSAGES, 1), // DMs
        SwipePage(Routes.MESSAGES, 2), // Groups
        SwipePage(Routes.ME), // Profile
    )

    fun indexOf(route: String, inner: Int = 0): Int = pages.indexOfFirst { it.route == route && it.inner == inner }

    /** The stop after ([forward]) or before [index], or null at either end of the line. */
    fun neighbour(index: Int, forward: Boolean): SwipePage? =
        if (index !in pages.indices) null else pages.getOrNull(if (forward) index + 1 else index - 1)

    /** What a sideways drag of [dx] px means: true = next stop (finger moved left), false = previous, null = too short. */
    fun direction(dx: Float, threshold: Float): Boolean? = when {
        dx <= -threshold -> true
        dx >= threshold -> false
        else -> null
    }
}

/**
 * Pages to land on when a swipe arrives at a screen that has pages of its own. The screens watch these,
 * so an arrival from Explore opens Home on Network, and an arrival from Profile opens Messages on Groups.
 */
class TabSwipe {
    val homePage = MutableStateFlow<Int?>(null)
    val inboxTab = MutableStateFlow<Int?>(null)

    /** Which Notifications filter to open on: 0 All, 1 Mentions. */
    val notificationFilter = MutableStateFlow<Int?>(null)

    /** Set to put Profile back on its first tab. */
    val profileReset = MutableStateFlow(false)

    fun select(page: SwipePage) {
        when (page.route) {
            Routes.HOME -> homePage.value = page.inner
            Routes.MESSAGES -> inboxTab.value = page.inner
            Routes.NOTIFICATIONS -> notificationFilter.value = page.inner
            // Profile has no pages in the swipe order, so arriving always means its first tab.
            Routes.ME -> profileReset.value = true
        }
    }

    /**
     * A tap on a tab's icon in the bar opens that tab's first page, however you left it (a swipe may have
     * moved it to Network, DMs, Mentions or Posts): Following, All, All, and Profile's first tab.
     */
    fun reset(route: String) {
        when (route) {
            Routes.HOME -> homePage.value = 0
            Routes.MESSAGES -> inboxTab.value = 0
            Routes.NOTIFICATIONS -> notificationFilter.value = 0
            Routes.ME -> profileReset.value = true
        }
    }
}

/** Moves to [page]: sets its inner page, and changes tab if it is on another one. */
fun Navigator.swipeTo(page: SwipePage, swipe: TabSwipe) {
    swipe.select(page)
    if (controller.currentDestination?.route != page.route) tab(page.route)
}

/** Distance a drag must cover before it counts as a swipe between tabs. */
private val SWIPE_DISTANCE = 72.dp

/**
 * For a screen that is one stop in [SwipeOrder] (route, and which page of it): a sideways drag anywhere
 * on it goes to the stop before or after. Vertical scrolling is untouched, and a child that handles
 * horizontal drags itself (a carousel, a row that scrolls sideways) keeps them.
 */
@Composable
fun Modifier.tabSwipe(route: String, inner: Int = 0): Modifier {
    val nav = LocalNavigator.current
    val swipe = LocalAppContainer.current.tabSwipe
    val haptics = rememberHaptics()
    val index = rememberUpdatedState(SwipeOrder.indexOf(route, inner))
    return pointerInput(Unit) {
        var dx = 0f
        val threshold = SWIPE_DISTANCE.toPx()
        detectHorizontalDragGestures(
            onDragStart = { dx = 0f },
            onDragCancel = { dx = 0f },
            onDragEnd = {
                val forward = SwipeOrder.direction(dx, threshold)
                dx = 0f
                val target = forward?.let { SwipeOrder.neighbour(index.value, it) }
                if (target != null) {
                    haptics.select()
                    nav.swipeTo(target, swipe)
                }
            },
            onHorizontalDrag = { _, d -> dx += d },
        )
    }
}

/**
 * Like [tabSwipe] for Home, whose pager already takes sideways drags: only what the pager cannot use (a drag
 * past Network, or before Following) is a swipe between tabs. [page] is the pager's current page.
 */
@Composable
fun Modifier.tabSwipeAtEdges(page: () -> Int): Modifier {
    val nav = LocalNavigator.current
    val swipe = LocalAppContainer.current.tabSwipe
    val haptics = rememberHaptics()
    val current = rememberUpdatedState(page)
    val threshold = with(androidx.compose.ui.platform.LocalDensity.current) { SWIPE_DISTANCE.toPx() }
    val connection = remember(nav, swipe) {
        object : NestedScrollConnection {
            private var leftover = 0f

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) leftover += available.x // what the pager had no room for
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                val forward = SwipeOrder.direction(leftover, threshold)
                leftover = 0f
                val target = forward?.let { SwipeOrder.neighbour(SwipeOrder.indexOf(Routes.HOME, current.value()), it) }
                if (target != null) {
                    haptics.select()
                    nav.swipeTo(target, swipe)
                }
                return Velocity.Zero
            }
        }
    }
    return nestedScroll(connection)
}
