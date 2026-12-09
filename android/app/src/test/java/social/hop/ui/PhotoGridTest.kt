package social.hop.ui

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.Post
import social.hop.data.model.PostImage
import social.hop.ui.profile.loadPhotoPage

class PhotoGridTest {
    private val maya = TestData.person("maya")
    private val kenji = TestData.person("kenji")
    private fun img(n: Int) = PostImage("h$n", 100, 100, ByteArray(0), true)

    private fun photo(id: String, ts: Long, images: Int = 1) =
        TestData.post(id, maya, ts).copy(images = (1..images).map { img(id.hashCode() + it) }, isPhoto = true)

    private fun text(id: String, ts: Long) = TestData.post(id, maya, ts)

    /** A timeline newest-first, served the way `postsBy` pages it. */
    private fun source(all: List<Post>, calls: MutableList<Long?> = mutableListOf()): suspend (Int, Long?) -> List<Post> = { limit, before ->
        calls += before
        all.filter { before == null || it.cursorTs < before }.take(limit)
    }

    @Test
    fun keepsOnlyTheirOwnPostsWithImages() = runTest {
        val all = listOf(
            photo("p3", 30),
            text("t2", 20),
            TestData.post("r1", kenji, 15).copy(images = listOf(img(1)), repostedBy = maya), // a repost of someone's photo
            TestData.post("k1", kenji, 12).copy(images = listOf(img(2))),                     // someone else's post
            photo("p1", 10, images = 3),
        )
        val page = loadPhotoPage(maya.feed, 20, null, source(all))
        assertEquals(listOf("p3", "p1"), page.map { it.id })
    }

    @Test
    fun skipsDeletedPosts() = runTest {
        val deleted = photo("gone", 20).copy(text = null)
        val page = loadPhotoPage(maya.feed, 20, null, source(listOf(deleted, photo("p1", 10))))
        assertEquals(listOf("p1"), page.map { it.id })
    }

    @Test
    fun scansPastTextPostsToFillAPage() = runTest {
        // 100 text posts newer than the only photo: one scan of 40 finds nothing.
        val all = (200 downTo 101).map { text("t$it", it.toLong()) } + photo("p1", 5)
        val page = loadPhotoPage(maya.feed, 20, null, source(all))
        assertEquals(listOf("p1"), page.map { it.id })
    }

    @Test
    fun fullPageStopsAtTheLimitAndPagesOnFromItsLastPost() = runTest {
        val all = (50 downTo 1).map { photo("p$it", it.toLong()) }
        val first = loadPhotoPage(maya.feed, 20, null, source(all))
        assertEquals(20, first.size)
        assertEquals("p50", first.first().id)
        val second = loadPhotoPage(maya.feed, 20, first.minOf { it.cursorTs }, source(all))
        assertEquals("p30", second.first().id)
        assertEquals(20, second.size)
        val third = loadPhotoPage(maya.feed, 20, second.minOf { it.cursorTs }, source(all))
        assertEquals(10, third.size) // short page: the pager reads this as the end
    }

    @Test
    fun noPhotosEndsQuicklyAndEmpty() = runTest {
        val calls = mutableListOf<Long?>()
        val page = loadPhotoPage(maya.feed, 20, null, source((10 downTo 1).map { text("t$it", it.toLong()) }, calls))
        assertTrue(page.isEmpty())
        assertEquals(1, calls.size)
    }
}
