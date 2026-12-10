package social.hop.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test
import social.hop.ui.TestData.person
import social.hop.ui.components.ProfileTap

/** #78: tapping a person opens their profile. */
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
}
