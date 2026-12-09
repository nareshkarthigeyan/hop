package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeOrderTest {
    private val order = SwipeOrder.pages

    @Test
    fun theOrderIsFollowingNetworkExploreNotificationsAllMentionsMessagesThenProfile() {
        assertEquals(
            listOf(
                SwipePage(Routes.HOME, 0), SwipePage(Routes.HOME, 1),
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
    fun swipingBackWalksItInReverseAndStopsAtFollowing() {
        assertNull(SwipeOrder.neighbour(0, forward = false))
        assertEquals(SwipePage(Routes.HOME, 1), SwipeOrder.neighbour(SwipeOrder.indexOf(Routes.DISCOVER), forward = false))
        assertEquals(SwipePage(Routes.MESSAGES, 2), SwipeOrder.neighbour(SwipeOrder.indexOf(Routes.ME), forward = false))
        // Back from Messages All lands on Mentions, then All, then Explore.
        assertEquals(SwipePage(Routes.NOTIFICATIONS, 1), SwipeOrder.neighbour(SwipeOrder.indexOf(Routes.MESSAGES, 0), forward = false))
        assertEquals(SwipePage(Routes.NOTIFICATIONS, 0), SwipeOrder.neighbour(SwipeOrder.indexOf(Routes.NOTIFICATIONS, 1), forward = false))
        assertEquals(SwipePage(Routes.DISCOVER), SwipeOrder.neighbour(SwipeOrder.indexOf(Routes.NOTIFICATIONS, 0), forward = false))
    }

    @Test
    fun crossingBetweenTabsLandsOnTheRightInnerPage() {
        // Network to Explore, Notifications into Messages All, Groups into Profile.
        assertEquals(SwipePage(Routes.DISCOVER), SwipeOrder.neighbour(SwipeOrder.indexOf(Routes.HOME, 1), true))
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
        assertTrue(s.profileReset.value)       // the first tab
        // Explore has no pages, so a tap there sets nothing.
        val fresh = TabSwipe()
        fresh.reset(Routes.DISCOVER)
        assertNull(fresh.homePage.value)
        assertNull(fresh.inboxTab.value)
        assertNull(fresh.notificationFilter.value)
        assertTrue(!fresh.profileReset.value)
    }

    @Test
    fun arrivingOnNotificationsOpensAllOrMentionsAndProfileItsFirstTab() {
        val s = TabSwipe()
        s.select(SwipePage(Routes.NOTIFICATIONS, 1)) // back from Messages
        assertEquals(1, s.notificationFilter.value)
        s.select(SwipePage(Routes.NOTIFICATIONS, 0)) // on from Explore
        assertEquals(0, s.notificationFilter.value)
        s.select(SwipePage(Routes.ME))
        assertTrue(s.profileReset.value)
    }
}
