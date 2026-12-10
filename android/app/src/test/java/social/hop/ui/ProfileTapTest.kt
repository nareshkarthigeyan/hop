package social.hop.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.Group
import social.hop.data.model.GroupRole
import social.hop.ui.TestData.person
import social.hop.ui.components.ProfileTap
import social.hop.ui.messages.memberHasOptions

/** #77 / #78: tapping a person opens their profile. */
class ProfileTapTest {
    private val maya = person("maya", "Maya Okafor")
    private val me = person("me", "Sam Rivera", hop = 0)

    @Test
    fun labelNamesThePersonOrSaysYours() {
        assertEquals("Open Maya Okafor's profile", ProfileTap.label(maya))
        assertEquals("Open your profile", ProfileTap.label(me))
    }

    @Test
    fun outsetMakesSmallTargets48dp() {
        assertEquals(4.dp, ProfileTap.outset(40.dp))
        assertEquals(6.dp, ProfileTap.outset(36.dp))
        assertEquals(10.dp, ProfileTap.outset(28.dp))
        // Already big enough: nothing to add.
        assertEquals(0.dp, ProfileTap.outset(48.dp))
        assertEquals(0.dp, ProfileTap.outset(64.dp))
        for (size in listOf(18, 26, 32, 40)) {
            assertEquals(ProfileTap.MinTarget, size.dp + ProfileTap.outset(size.dp) * 2)
        }
    }

    @Test
    fun memberOptionsOnlyWhenTheSheetHasMoreThanTheProfile() {
        val g = Group(id = "g", name = "Choir", members = listOf(me, maya), admin = me.feed, lastText = null, lastTs = null, unread = 0, iAmMember = true)
        // Anyone else can at least be messaged.
        assertTrue(memberHasOptions(g, maya))
        // My own row: only an admin has something (stepping down).
        assertFalse(memberHasOptions(g, me))
        assertTrue(memberHasOptions(g.copy(myRole = GroupRole.Admin), me))
        assertFalse(memberHasOptions(g.copy(myRole = GroupRole.Owner), me))
    }
}
