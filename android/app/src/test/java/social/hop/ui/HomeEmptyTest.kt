package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.ui.home.EmptyAction
import social.hop.ui.home.HomeEmpty
import social.hop.ui.home.Reach
import social.hop.ui.home.StarterFacts
import social.hop.ui.home.StarterItem
import social.hop.ui.home.StarterRules

class HomeEmptyTest {
    @Test
    fun nobodyAddedYetAsksYouToFindPeople() {
        val copy = HomeEmpty.friends(following = 0, reach = Reach.Alone)
        assertEquals("Quiet in here", copy.title)
        assertEquals(EmptyAction.FindPeople, copy.action)
        // Not read yet: the same, never a "waiting" that may not be true.
        assertEquals(copy, HomeEmpty.friends(following = null, reach = null))
    }

    @Test
    fun afterAddingPeopleItSaysWhyItIsEmpty() {
        for (reach in listOf(null, Reach.Waiting)) {
            val copy = HomeEmpty.friends(following = 2, reach = reach)
            assertEquals("Waiting for posts", copy.title)
            assertTrue(copy.body, copy.body.startsWith("You've added 2 people."))
            assertTrue(copy.body.contains("phones have connected"))
            assertEquals(EmptyAction.Post, copy.action)
        }
        assertTrue(HomeEmpty.friends(following = 1, reach = null).body.startsWith("You've added 1 person."))
    }

    @Test
    fun offlineSaysPostsComeOnceBackOnline() {
        val copy = HomeEmpty.friends(following = 3, reach = Reach.Offline)
        assertTrue(copy.body.contains("back online"))
        assertNull(copy.action)
    }

    /** The bug: the checklist said "Add a friend" was done while the empty feed said to add friends. */
    @Test
    fun theChecklistAndTheEmptyFeedAgree() {
        for (following in 0..3) {
            val facts = StarterFacts(following = following, posts = 0, hasPhoto = false, notificationsOn = false, backupChecked = false)
            val added = StarterRules.done(StarterItem.AddFriend, facts)
            val copy = HomeEmpty.friends(following, reach = null)
            if (added) assertNotEquals(EmptyAction.FindPeople, copy.action) else assertEquals(EmptyAction.FindPeople, copy.action)
        }
    }
}
