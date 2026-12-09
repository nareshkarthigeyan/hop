package social.hop.ui

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.model.ImageInput

class ProfileCountsTest {
    private val dispatcher = StandardTestDispatcher()
    private fun backend() = FakeBackend({ 1_765_190_000_000L }, dispatcher = dispatcher, startOnboarded = true)
    private var n = 0
    private fun image() = ImageInput(ByteArray(8) { (n++).toByte() }, ByteArray(8), 10, 10, "image/webp")

    @Test
    fun postsExcludeThePhotosAndNeitherCountsTheOther() {
        val p = TestData.person("maya").copy(postsCount = 7, photosCount = 3)
        assertEquals(4, p.textPostsCount)
        assertEquals(3, p.photosCount)
        // Never negative, even if a stale profile reports more photos than posts.
        assertEquals(0, TestData.person("kenji").copy(postsCount = 1, photosCount = 5).textPostsCount)
        assertEquals(5, TestData.person("zed").copy(postsCount = 5).textPostsCount)
    }

    @Test
    fun aPhotoRaisesThePhotoCountAndAPostRaisesThePostCount() = runTest(dispatcher) {
        val b = backend()
        val me = b.me().feed
        val before = b.profile(me)
        b.postPhoto("shot", listOf(image()))
        val afterPhoto = b.profile(me)
        assertEquals(before.photosCount + 1, afterPhoto.photosCount)
        assertEquals(before.textPostsCount, afterPhoto.textPostsCount)

        b.post("words", null, null)
        val afterPost = b.profile(me)
        assertEquals(afterPhoto.photosCount, afterPost.photosCount)
        assertEquals(afterPhoto.textPostsCount + 1, afterPost.textPostsCount)

        // A photo with an attached-image post is a post, not a photo.
        b.postWithImages("a long text post that has a picture attached to it, not a photo", null, null, listOf(image()))
        val afterAttached = b.profile(me)
        assertEquals(afterPost.photosCount, afterAttached.photosCount)
        assertEquals(afterPost.textPostsCount + 1, afterAttached.textPostsCount)
    }

    @Test
    fun archivingAPhotoRemovesItFromTheCount() = runTest(dispatcher) {
        val b = backend()
        val me = b.me().feed
        val shot = b.postPhoto("shot", listOf(image()))
        val with = b.profile(me).photosCount
        b.archivePost(shot.id)
        assertEquals(with - 1, b.profile(me).photosCount)
        b.unarchivePost(shot.id)
        assertEquals(with, b.profile(me).photosCount)
    }
}
