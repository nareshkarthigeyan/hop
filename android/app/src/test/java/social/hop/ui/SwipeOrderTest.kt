package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeOrderTest {
    private val order = SwipeOrder.pages

    @Test
    fun theOrderIsHomeExploreNotificationsAllMentionsMessagesThenProfile() {
        assertEquals(
            listOf(
                SwipePage(Routes.HOME, 0),
                SwipePage(Routes.DISCOVER), SwipePage(Routes.NOTIFICATIONS, 0), SwipePage(Routes.NOTIFICATIONS, 1),
                SwipePage(Routes.MESSAGES, 0), SwipePage(Routes.MESSAGES, 1), SwipePage(Routes.MESSAGES, 2),
                SwipePage(Routes.ME),
            ),
            order,
        )
    }

    @Test
    fun everyBottomTabIsReachableBySwiping() {
        assertEquals(Routes.tabs, order.map { it.route }.toSet())
        assertEquals(order.size, order.toSet().size) // no stop twice
    }

    @Test
    fun swipingForwardWalksTheWholeLine() {
        var at = 0
        val visited = mutableListOf(order[at])
        while (true) {
            val next = SwipeOrder.neighbour(at, forward = true) ?: break
            at = SwipeOrder.indexOf(next.route, next.inner)
            visited += next
        }
        assertEquals(order, visited)
        assertNull("nothing after Profile", SwipeOrder.neighbour(order.lastIndex, forward = true))
    }

    @Test
    fun swipingBackWalksItInReverseAndStopsAtHome() {
        assertNull(SwipeOrder.neighbour(0, forward = false))
        // profile (#97): Home has one page; Network is gone.
        assertEquals(SwipePage(Routes.HOME, 0), SwipeOrder.neighbour(SwipeOrder.indexOf(Routes.DISCOVER), forward = false))
        assertEquals(-1, SwipeOrder.indexOf(Routes.HOME, 1))
        assertEquals(SwipePage(Routes.MESSAGES, 2), SwipeOrder.neighbour(SwipeOrder.indexOf(Routes.ME), forward = false))
        // Back from Messages All lands on Mentions, then All, then Explore.
        assertEquals(SwipePage(Routes.NOTIFICATIONS, 1), SwipeOrder.neighbour(SwipeOrder.indexOf(Routes.MESSAGES, 0), forward = false))
        assertEquals(SwipePage(Routes.NOTIFICATIONS, 0), SwipeOrder.neighbour(SwipeOrder.indexOf(Routes.NOTIFICATIONS, 1), forward = false))
        assertEquals(SwipePage(Routes.DISCOVER), SwipeOrder.neighbour(SwipeOrder.indexOf(Routes.NOTIFICATIONS, 0), forward = false))
    }

    @Test
    fun crossingBetweenTabsLandsOnTheRightInnerPage() {
        // Home to Explore, Notifications into Messages All, Groups into Profile.
        assertEquals(SwipePage(Routes.DISCOVER), SwipeOrder.neighbour(SwipeOrder.indexOf(Routes.HOME, 0), true))
        assertEquals(SwipePage(Routes.NOTIFICATIONS, 0), SwipeOrder.neighbour(SwipeOrder.indexOf(Routes.DISCOVER), true))
        assertEquals(SwipePage(Routes.NOTIFICATIONS, 1), SwipeOrder.neighbour(SwipeOrder.indexOf(Routes.NOTIFICATIONS, 0), true))
        assertEquals(SwipePage(Routes.MESSAGES, 0), SwipeOrder.neighbour(SwipeOrder.indexOf(Routes.NOTIFICATIONS, 1), true))
        assertEquals(SwipePage(Routes.ME), SwipeOrder.neighbour(SwipeOrder.indexOf(Routes.MESSAGES, 2), true))
        // Inside Messages the stops stay on the same tab.
        assertEquals(SwipePage(Routes.MESSAGES, 1), SwipeOrder.neighbour(SwipeOrder.indexOf(Routes.MESSAGES, 0), true))
    }

    @Test
    fun anUnknownStopHasNoNeighbours() {
        assertEquals(-1, SwipeOrder.indexOf("settings"))
        assertNull(SwipeOrder.neighbour(-1, true))
        assertNull(SwipeOrder.neighbour(99, false))
    }

    @Test
    fun aDragLeftIsForwardARightDragIsBackAndAShortOneIsNothing() {
        val t = 72f
        assertEquals(true, SwipeOrder.direction(-120f, t))
        assertEquals(false, SwipeOrder.direction(120f, t))
        assertEquals(true, SwipeOrder.direction(-72f, t)) // exactly the distance counts
        assertNull(SwipeOrder.direction(-71f, t))
        assertNull(SwipeOrder.direction(40f, t))
        assertNull(SwipeOrder.direction(0f, t))
    }

    @Test
    fun arrivingOnHomeOrMessagesSetsTheirPageAndOtherTabsSetNothing() {
        val s = TabSwipe()
        s.select(SwipePage(Routes.HOME, 1))
        assertEquals(1, s.homePage.value)
        assertNull(s.inboxTab.value)
        s.select(SwipePage(Routes.MESSAGES, 2))
        assertEquals(2, s.inboxTab.value)
        s.select(SwipePage(Routes.ME))
        s.select(SwipePage(Routes.DISCOVER))
        assertEquals(1, s.homePage.value) // untouched
        assertEquals(2, s.inboxTab.value)
        assertTrue(Routes.ME in Routes.tabs)
    }

    @Test
    fun tappingATabIconOpensItsFirstPage() {
        val s = TabSwipe()
        s.reset(Routes.HOME)
        s.reset(Routes.MESSAGES)
        s.reset(Routes.NOTIFICATIONS)
        s.reset(Routes.ME)
        assertEquals(0, s.homePage.value)      // Following
        assertEquals(0, s.inboxTab.value)      // All
        assertEquals(0, s.notificationFilter.value) // All
        assertEquals(0, s.profileTab.value)    // Posts
        // Explore has no pages, so a tap there sets nothing.
        val fresh = TabSwipe()
        fresh.reset(Routes.DISCOVER)
        assertNull(fresh.homePage.value)
        assertNull(fresh.inboxTab.value)
        assertNull(fresh.notificationFilter.value)
        assertNull(fresh.profileTab.value)
    }

    @Test
    fun tappingATabIconReturnsToThePagePickedByHandNotOneASwipePassed() {
        val s = TabSwipe()
        // A swipe that set a Home page the screen took, then a tap on Home: its first page.
        s.select(SwipePage(Routes.HOME, 1))
        s.homePage.value = null // the screen took it
        s.reset(Routes.HOME)
        assertEquals(0, s.homePage.value)
        // Someone who tapped DMs, Mentions or Replies gets them back from the bar.
        s.pick(Routes.MESSAGES, 1)
        s.pick(Routes.NOTIFICATIONS, 1)
        s.pick(Routes.ME, 1)
        s.select(SwipePage(Routes.MESSAGES, 2)) // a swipe passing Groups doesn't change the pick
        s.reset(Routes.MESSAGES)
        s.reset(Routes.NOTIFICATIONS)
        s.reset(Routes.ME)
        assertEquals(1, s.inboxTab.value)
        assertEquals(1, s.notificationFilter.value)
        assertEquals(1, s.profileTab.value)
        // Swiping onto Profile still opens Posts.
        s.select(SwipePage(Routes.ME))
        assertEquals(0, s.profileTab.value)
    }

    @Test
    fun onlyClearlySidewaysDragsCount() {
        assertTrue(SwipeOrder.isSideways(100f, 10f))
        assertTrue(SwipeOrder.isSideways(-100f, 49f))
        assertTrue(!SwipeOrder.isSideways(100f, 50f)) // a diagonal flick scrolls the list
        assertTrue(!SwipeOrder.isSideways(10f, 100f))
    }

    @Test
    fun pageIndicesMatchTheScreensEnumOrder() {
        // The screens map these indices through enum ordinals: keep both in step.
        assertEquals(listOf("All", "DMs", "Groups"), social.hop.ui.messages.InboxTab.entries.map { it.label })
        assertEquals(listOf("All", "Mentions"), social.hop.ui.notifications.NotificationFilter.entries.map { it.name })
    }

    @Test
    fun arrivingOnNotificationsOpensAllOrMentionsAndProfileItsFirstTab() {
        val s = TabSwipe()
        s.select(SwipePage(Routes.NOTIFICATIONS, 1)) // back from Messages
        assertEquals(1, s.notificationFilter.value)
        s.select(SwipePage(Routes.NOTIFICATIONS, 0)) // on from Explore
        assertEquals(0, s.notificationFilter.value)
        s.select(SwipePage(Routes.ME))
        assertEquals(0, s.profileTab.value)
    }
}
