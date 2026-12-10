package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.FeedFilter
import social.hop.data.feed.Moderation
import social.hop.data.model.PostImage

class FeedFilterTest {
    private val maya = TestData.person("maya")
    private val text = TestData.post("t", maya, 3)
    private val photo = TestData.post("p", maya, 2).copy(images = listOf(PostImage("h", 10, 10, ByteArray(0), true)), isPhoto = true)
    private val quiet = photo.copy(id = "q", isQuiet = true)
    private val pictured = TestData.post("i", maya, 1).copy(images = listOf(PostImage("h2", 10, 10, ByteArray(0), true)))
    private val all = listOf(text, photo, quiet)

    @Test
    fun homeShowsEverythingButQuietPhotosPostsOnlyOrEveryPhoto() {
        assertEquals(listOf("t", "p"), all.filter(FeedFilter.Everything::keep).map { it.id })
        assertEquals(listOf("t"), all.filter(FeedFilter.Posts::keep).map { it.id })
        assertEquals(listOf("p"), all.filter(FeedFilter.Photos::keep).map { it.id })
    }

    @Test
    fun aQuietPhotoIsInNoFeedWhateverTheFilter() {
        // #117: quiet keeps a photo out of Home (Friends and Network) under every filter; it lives on the profile.
        for (f in FeedFilter.entries) assertFalse(f.name, f.keep(quiet))
    }

    @Test
    fun mediaAlsoShowsPostsWithPicturesAttached() {
        assertEquals("Media", FeedFilter.Photos.title)
        assertEquals(listOf("p", "i"), (all + pictured).filter(FeedFilter.Photos::keep).map { it.id })
        assertTrue(FeedFilter.Posts.keep(pictured))
    }

    @Test
    fun deletedPostsAreLeftOutUnlessShowingThemIsOn() {
        val gone = text.copy(id = "d", text = null) // a tombstone
        val list = listOf(text, gone)
        assertEquals(listOf("t"), Moderation(emptySet(), emptyList(), hideDeleted = true).posts(list).map { it.id })
        assertEquals(listOf("t", "d"), Moderation(emptySet(), emptyList(), hideDeleted = false).posts(list).map { it.id })
        assertTrue(Moderation(emptySet(), emptyList(), hideDeleted = false).isEmpty)
        assertFalse(Moderation(emptySet(), emptyList(), hideDeleted = true).isEmpty)
    }
}
