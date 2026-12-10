package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.PhotoGridStyle
import social.hop.ui.profile.GridSync
import social.hop.ui.profile.ProfileLayout
import social.hop.ui.profile.ProfileTabs

class ProfileLayoutTest {
    @Test
    fun withoutOptionsTheCodeIsTheOldGridCode() {
        for (g in PhotoGridStyle.entries) {
            assertEquals(g.code, ProfileLayout(g).code)
            assertEquals(ProfileLayout(g), ProfileLayout.fromCode(g.code))
        }
        assertEquals(ProfileLayout(), ProfileLayout.fromCode(null))
    }

    @Test
    fun optionsRoundTripBesideTheGrid() {
        for (g in PhotoGridStyle.entries) for (m in listOf(false, true)) for (h in listOf(false, true)) {
            val l = ProfileLayout(g, mediaFirst = m, hideActivity = h)
            assertEquals(l, ProfileLayout.fromCode(l.code))
            assertTrue(l.code in 0..255) // it travels as a u8
        }
    }

    @Test
    fun anUnknownGridFromANewerAppStillReadsTheOptions() {
        val l = ProfileLayout.fromCode(0x0A or ProfileLayout.MEDIA_FIRST)
        assertEquals(PhotoGridStyle.DEFAULT, l.grid)
        assertTrue(l.mediaFirst)
        assertFalse(l.hideActivity)
    }

    @Test
    fun changingOnePartKeepsTheOthers() {
        val both = ProfileLayout(PhotoGridStyle.Large, mediaFirst = true, hideActivity = true).code
        assertEquals(ProfileLayout(PhotoGridStyle.Square, true, true), ProfileLayout.fromCode(ProfileLayout.withGrid(both, PhotoGridStyle.Square)))
        assertEquals(ProfileLayout(PhotoGridStyle.Large, false, true), ProfileLayout.fromCode(ProfileLayout.withFlag(both, PhotoGridStyle.Portrait, ProfileLayout.MEDIA_FIRST, false)))
        // Nothing published yet: my grid, plus the option.
        assertEquals(ProfileLayout(PhotoGridStyle.Original, mediaFirst = true), ProfileLayout.fromCode(ProfileLayout.withFlag(null, PhotoGridStyle.Original, ProfileLayout.MEDIA_FIRST, true)))
        assertEquals(PhotoGridStyle.Square.code, ProfileLayout.withGrid(null, PhotoGridStyle.Square))
        // A bit a newer app set is kept.
        assertEquals(0x80 or PhotoGridStyle.Large.code, ProfileLayout.withGrid(0x80, PhotoGridStyle.Large))
    }

    @Test
    fun theGridIsRepublishedOnlyForTheGridPart() {
        val withOptions = ProfileLayout(PhotoGridStyle.Large, mediaFirst = true).code
        assertFalse(GridSync.needsPublish(withOptions, PhotoGridStyle.Large))
        assertTrue(GridSync.needsPublish(withOptions, PhotoGridStyle.Square))
    }

    @Test
    fun tabsFollowTheOwnersChoice() {
        val all = listOf(ProfileTabs.POSTS, ProfileTabs.MEDIA, ProfileTabs.REPLIES, ProfileTabs.LIKES)
        assertEquals(all, ProfileLayout().tabs(isOwner = false))
        assertEquals(listOf(ProfileTabs.MEDIA, ProfileTabs.POSTS, ProfileTabs.REPLIES, ProfileTabs.LIKES), ProfileLayout(mediaFirst = true).tabs(isOwner = false))
        val hidden = ProfileLayout(mediaFirst = true, hideActivity = true)
        assertEquals(listOf(ProfileTabs.MEDIA, ProfileTabs.POSTS), hidden.tabs(isOwner = false))
        // The owner always has every tab.
        assertEquals(listOf(ProfileTabs.MEDIA, ProfileTabs.POSTS, ProfileTabs.REPLIES, ProfileTabs.LIKES), hidden.tabs(isOwner = true))
    }

    @Test
    fun theShownTabIsThePickedOneWhileItIsThereElseTheFirst() {
        val mediaFirst = ProfileLayout(mediaFirst = true, hideActivity = true).tabs(isOwner = false)
        assertEquals(ProfileTabs.MEDIA, ProfileTabs.shown(null, mediaFirst))
        assertEquals(ProfileTabs.POSTS, ProfileTabs.shown(ProfileTabs.POSTS, mediaFirst))
        // A picked tab the owner has since hidden: back to the first.
        assertEquals(ProfileTabs.MEDIA, ProfileTabs.shown(ProfileTabs.LIKES, mediaFirst))
    }
}
