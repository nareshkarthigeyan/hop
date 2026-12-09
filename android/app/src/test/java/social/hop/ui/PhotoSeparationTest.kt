package social.hop.ui

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.model.HopException
import social.hop.data.model.ImageInput
import social.hop.data.model.Post
import social.hop.data.model.PostImage
import social.hop.ui.common.loadFiltered
import social.hop.ui.profile.loadPhotoPage

class PhotoSeparationTest {
    private val maya = TestData.person("maya")
    private fun photo(id: String, ts: Long) =
        TestData.post(id, maya, ts).copy(images = listOf(PostImage("h$id", 10, 10, ByteArray(0), true)), isPhoto = true)

    private fun text(id: String, ts: Long) = TestData.post(id, maya, ts)

    private fun source(all: List<Post>): suspend (Int, Long?) -> List<Post> = { limit, before ->
        all.filter { before == null || it.cursorTs < before }.take(limit)
    }

    @Test
    fun aTextPostWithAnAttachedPictureIsNotAPhoto() = runTest {
        val attached = text("a", 3).copy(images = listOf(PostImage("ha", 10, 10, ByteArray(0), true)))
        val shared = photo("b", 2)
        val plain = text("c", 1)
        val grid = loadPhotoPage(maya.feed, 20, null, source(listOf(attached, shared, plain)))
        assertEquals(listOf("b"), grid.map { it.id })
    }

    @Test
    fun aMostlyTextFeedStillFillsAPhotoPage() = runTest {
        val all = (200 downTo 3).map { text("t$it", it.toLong()) } + listOf(photo("p2", 2), photo("p1", 1))
        assertEquals(listOf("p2", "p1"), loadFiltered(20, null, source(all)) { it.isPhoto }.map { it.id })
    }

    @Test
    fun photoPostsFromThePhotoFlowAreMarkedAndAttachedImagesAreNot() = runTest(dispatcher) {
        val b = backend()
        val shot = b.postPhoto("sunset", listOf(image()))
        val attached = b.postWithImages("a long enough text post that merely has a picture attached to it", null, null, listOf(image()))
        assertTrue(shot.isPhoto)
        assertFalse(attached.isPhoto)
        val me = b.me().feed
        val mine = b.postsBy(me, 50, null)
        assertTrue(mine.first { it.id == shot.id }.isPhoto)
        assertFalse(mine.first { it.id == attached.id }.isPhoto)
        try {
            b.postPhoto("nothing to show", emptyList())
            throw AssertionError("a photo post needs a photo")
        } catch (_: HopException) {
        }
    }

    // ---- archiving on the demo network ----

    private val dispatcher = StandardTestDispatcher()
    private fun backend() = FakeBackend({ 1_765_190_000_000L }, dispatcher = dispatcher, startOnboarded = true)
    private fun image() = ImageInput(ByteArray(8), ByteArray(8), 10, 10, "image/webp")

    @Test
    fun archivedPhotoLeavesEveryListAndComesBack() = runTest(dispatcher) {
        val b = backend()
        val me = b.me().feed
        val shot = b.postWithImages("sunset", null, null, listOf(image()))
        assertTrue(b.postsBy(me, 50, null).any { it.id == shot.id })

        b.archivePost(shot.id)
        assertFalse(b.postsBy(me, 50, null).any { it.id == shot.id })
        assertFalse(b.homeTimeline(50, null).any { it.id == shot.id })
        assertFalse(b.search("sunset").posts.any { it.id == shot.id })
        assertEquals(listOf(shot.id), b.archivedPosts(50, null).map { it.id })

        b.unarchivePost(shot.id)
        assertTrue(b.postsBy(me, 50, null).any { it.id == shot.id })
        assertTrue(b.archivedPosts(50, null).isEmpty())
    }

    @Test
    fun onlyYourOwnPostsCanBeArchived() = runTest(dispatcher) {
        val b = backend()
        val theirs = b.homeTimeline(20, null).first { !it.author.isMe }
        try {
            b.archivePost(theirs.id)
            throw AssertionError("archiving someone else's post must fail")
        } catch (_: HopException) {
        }
    }
}
