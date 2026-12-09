package social.hop.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.positionChange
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
    /** A drag counts as sideways when it is more than twice as wide as it is tall. */
    fun isSideways(dx: Float, dy: Float): Boolean = kotlin.math.abs(dx) > 2 * kotlin.math.abs(dy)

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

    /** Which of Profile's own tabs to open on (Posts, Replies, Likes). */
    val profileTab = MutableStateFlow<Int?>(null)

    /**
     * The page picked by hand in each tab, by tapping its header (Network, DMs, Mentions, Replies). Pages a
     * swipe only passed through don't count. Kept in memory: a fresh start opens every tab on its first page.
     */
    private val picked = mutableMapOf<String, Int>()

    /** The user tapped page [inner] in [route]'s header. */
    fun pick(route: String, inner: Int) {
        picked[route] = inner
    }

    fun pickedPage(route: String): Int = picked[route] ?: 0

    fun select(page: SwipePage) {
        when (page.route) {
            Routes.HOME -> homePage.value = page.inner
            Routes.MESSAGES -> inboxTab.value = page.inner
            Routes.NOTIFICATIONS -> notificationFilter.value = page.inner
            // Profile has no pages in the swipe order, so arriving always means its first tab.
            Routes.ME -> profileTab.value = 0
        }
    }

    /**
     * A tap on a tab's icon in the bar opens the page you last picked there by hand, or its first page:
     * after swiping Following → Network → Explore, Home opens on Following again, but someone who tapped
     * DMs keeps DMs.
     */
    fun reset(route: String) {
        val page = pickedPage(route)
        when (route) {
            Routes.HOME -> homePage.value = page
            Routes.MESSAGES -> inboxTab.value = page
            Routes.NOTIFICATIONS -> notificationFilter.value = page
            Routes.ME -> profileTab.value = page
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
        val threshold = SWIPE_DISTANCE.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val forward = awaitSidewaysSwipe(down.id, viewConfiguration.touchSlop, threshold) ?: return@awaitEachGesture
            val target = SwipeOrder.neighbour(index.value, forward) ?: return@awaitEachGesture
            haptics.select()
            nav.swipeTo(target, swipe)
        }
    }
}

/**
 * Follows one finger until it lifts. Past the touch slop the drag must be clearly sideways (more than twice
 * as wide as it is tall) and not taken by a child (a list scrolling, a row that scrolls sideways): otherwise
 * it is left alone, so a slightly diagonal flick still scrolls the list. A claimed drag counts when it ends
 * at least [threshold] px from where it started: true for a swipe to the left (next stop), false for right.
 * [wants] says whether this handler takes a drag in that direction; if not, the drag is left unconsumed
 * for a handler further out (the photo albums hand their first and last edges to the tab swipe).
 */
internal suspend fun AwaitPointerEventScope.awaitSidewaysSwipe(
    pointer: PointerId,
    slop: Float,
    threshold: Float,
    wants: (forward: Boolean) -> Boolean = { true },
): Boolean? {
    var total = Offset.Zero
    var claimed = false
    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == pointer } ?: return null
        if (!change.pressed) return if (claimed) SwipeOrder.direction(total.x, threshold) else null
        if (!claimed && change.isConsumed) return null // a child took this drag
        total += change.positionChange()
        if (!claimed && total.getDistance() > slop) {
            // Not sideways, or a direction this handler has no page for: leave it to the list or the parent.
            if (!SwipeOrder.isSideways(total.x, total.y) || !wants(total.x < 0)) return null
            claimed = true
        }
        if (claimed) change.consume()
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
